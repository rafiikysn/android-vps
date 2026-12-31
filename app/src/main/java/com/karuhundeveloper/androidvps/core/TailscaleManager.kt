package com.karuhundeveloper.androidvps.core

import org.json.JSONObject

/**
 * Tailscale CLI inside the chroot. Only the daemon is a service (`tailscaled`); this class
 * drives `tailscale status/up/down/funnel` on top of it.
 */
class TailscaleManager(private val chroot: Chroot) {

    data class Status(
        val connected: Boolean = false,
        val ip: String? = null,
        val host: String? = null,
        val state: String? = null,
        val error: String? = null,
    )

    data class FunnelEntry(
        val host: String,
        val publicPort: Int,
        val targetPort: Int,
        val proxy: String,
    ) {
        val url: String
            get() = if (publicPort == 443) "https://$host/" else "https://$host:$publicPort/"
    }

    data class FunnelStatus(
        val entries: List<FunnelEntry> = emptyList(),
        val error: String? = null,
    )

    /** Resolve whichever tailscaled socket is alive inside the chroot (own daemon or an adopted node). */
    private fun socket(): String {
        val (_, out) = chroot.execCapture(
            "ls /run/tailscale*.sock /var/run/tailscale*.sock 2>/dev/null | head -n1", 4_000,
        )
        return out.trim().lines().firstOrNull()?.takeIf { it.startsWith("/") }
            ?: "/run/tailscale/tailscaled.sock"
    }

    private fun ts(args: String): String = "tailscale --socket=${Root.q(socket())} $args"

    fun status(): Status {
        val (code, text) = chroot.execCapture(ts("status --json > /tmp/ts-status.json 2>/dev/null; head -c 6000 /tmp/ts-status.json"), 8_000)
        android.util.Log.i("AndroidVPS", "ts status code=$code len=${text.length} head=${text.take(70).replace('\n', ' ')}")
        if (!text.contains("BackendState")) return Status(error = "tailscale status failed")
        val state = Regex(""""BackendState"\s*:\s*"([^"]+)"""").find(text)?.groupValues?.get(1)
        val ip = Regex(""""TailscaleIPs"\s*:\s*\[\s*"([0-9.]+)"""").find(text)?.groupValues?.get(1)
        val host = Regex(""""DNSName"\s*:\s*"([^"]+)"""").find(text)?.groupValues?.get(1)?.trimEnd('.')
        return Status(connected = state == "Running", ip = ip, host = host, state = state)
    }

    fun up(authKey: String, hostname: String = "androidvps"): Boolean {
        val key = authKey.trim()
        val args = buildString {
            append(ts("up --hostname=")).append(Root.q(hostname))
            append(" --accept-routes=false")
            if (key.isNotEmpty()) append(" --authkey=").append(Root.q(key))
        }
        val (code, _) = chroot.execCapture("timeout 40 $args 2>&1")
        return code == 0
    }

    fun down(): Boolean = chroot.execCapture(ts("down 2>&1")).first == 0

    /** Parse `tailscale funnel status --json` into public URLs and their proxy targets. */
    fun funnelStatus(): List<FunnelEntry> = funnelStatusChecked().entries

    /**
     * Same as [funnelStatus] but keeps the CLI error text so the UI can show why the
     * status could not be read instead of pretending nothing is published.
     */
    fun funnelStatusChecked(): FunnelStatus {
        val (code, text) = chroot.execCapture(ts("funnel status --json 2>&1"), 8_000)
        android.util.Log.i("AndroidVPS", "ts funnel code=$code len=${text.length} head=${text.take(70).replace('\n', ' ')}")
        val trimmed = text.trim()
        if (code != 0) {
            return FunnelStatus(error = "tailscale funnel status exited $code" + tailscaleTail(trimmed))
        }
        if (trimmed.isEmpty()) return FunnelStatus()
        if (!trimmed.contains("{")) return FunnelStatus(error = "Unexpected funnel status output" + tailscaleTail(trimmed))
        val out = mutableListOf<FunnelEntry>()
        var parseError: String? = null
        runCatching {
            val json = JSONObject(trimmed.substring(trimmed.indexOf('{'), trimmed.lastIndexOf('}') + 1))
            val allow = json.optJSONObject("AllowFunnel") ?: JSONObject()
            val web = json.optJSONObject("Web") ?: JSONObject()
            for (key in allow.keys()) {
                if (!allow.optBoolean(key, false)) continue
                val host = key.substringBeforeLast(':')
                val publicPort = key.substringAfterLast(':', "443").toIntOrNull() ?: 443
                var proxy = ""
                for (hostKey in web.keys()) {
                    // Web maps keys by host:port. Match the exact public port so 443's proxy
                    // is never reused for 8443 (or vice versa).
                    if (hostKey != key && hostKey != host) continue
                    val handlers = web.optJSONObject(hostKey)?.optJSONObject("Handlers") ?: continue
                    for (pathKey in handlers.keys()) {
                        val p = handlers.optJSONObject(pathKey)?.optString("Proxy").orEmpty()
                        if (p.isNotBlank()) { proxy = p; break }
                    }
                    if (proxy.isNotBlank()) break
                }
                val target = Regex(":(\\d+)").find(proxy)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                out += FunnelEntry(host, publicPort, target, proxy)
            }
        }.onFailure { parseError = "Could not parse funnel status: ${it.message ?: "invalid JSON"}" }
        return FunnelStatus(out, parseError)
    }

    private fun tailscaleTail(text: String): String {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val tail = lines.takeLast(4).joinToString(" · ")
        return if (tail.isBlank()) "" else ": ${tail.take(400)}"
    }

    /** Starts Funnel for [targetPort] on [publicPort]; failures carry the exact CLI output. */
    fun funnelOnResult(targetPort: Int, publicPort: Int = 443): Result<Unit> {
        val args = ts("funnel --bg --https=$publicPort $targetPort")
        val (code, out) = chroot.execCapture("timeout 30 $args 2>&1", 35_000)
        if (code == 0) return Result.success(Unit)
        val msg = out.lines().map { it.trim() }.filter { it.isNotEmpty() }.takeLast(6).joinToString(" · ")
        return Result.failure(
            IllegalStateException(
                when {
                    code == 124 -> "tailscale funnel timed out after 30s"
                    msg.isNotBlank() -> msg.take(500)
                    else -> "tailscale funnel exited with code $code"
                },
            ),
        )
    }

    fun funnelOn(targetPort: Int, publicPort: Int = 443): Boolean =
        funnelOnResult(targetPort, publicPort).isSuccess

    fun funnelResetResult(): Result<Unit> {
        val (code, out) = chroot.execCapture("timeout 30 ${ts("funnel reset 2>&1")}", 35_000)
        if (code == 0) return Result.success(Unit)
        val msg = out.lines().map { it.trim() }.filter { it.isNotEmpty() }.takeLast(6).joinToString(" · ")
        return Result.failure(
            IllegalStateException(if (msg.isNotBlank()) msg.take(500) else "tailscale funnel reset exited $code"),
        )
    }

    /** Turns off only one public Funnel port, leaving the other port alive. */
    fun funnelOffResult(publicPort: Int): Result<Unit> {
        val (code, out) = chroot.execCapture(
            "timeout 30 ${ts("funnel --https=$publicPort off")} 2>&1", 35_000,
        )
        if (code == 0) return Result.success(Unit)
        val msg = out.lines().map { it.trim() }.filter { it.isNotEmpty() }.takeLast(6).joinToString(" · ")
        return Result.failure(
            IllegalStateException(
                if (msg.isNotBlank()) msg.take(500)
                else "tailscale funnel --https=$publicPort off exited $code",
            ),
        )
    }

    fun funnelOff(): Boolean = funnelOffResult(443).isSuccess

    /** Command line for the supervised `tailscaled` service. Keeps an adopted node's socket/state. */
    fun daemonCommand(): String {
        val sock = socket()
        val customDir = if (sock.startsWith("/run/tailscale/")) null
        else "/var/lib/tailscale-" + sock.substringAfterLast("tailscale-").substringBefore(".sock")
        val dir = customDir ?: "/var/lib/tailscale"
        val port = if (customDir?.endsWith("-aipocket") == true) " --port=41642" else ""
        return "tailscaled --tun=userspace-networking --socket=$sock --statedir=$dir " +
            "--state=$dir/tailscaled.state$port"
    }
}
