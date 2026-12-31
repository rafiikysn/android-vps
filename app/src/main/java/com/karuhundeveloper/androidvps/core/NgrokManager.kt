package com.karuhundeveloper.androidvps.core

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** ngrok CLI v3 inside the chroot, driven by authtoken + a generated ngrok.yml. */
class NgrokManager(private val chroot: Chroot) {

    data class Tunnel(val name: String, val port: Int, val url: String?)

    private val CONFIG = "/root/.config/ngrok/ngrok.yml"
    private val http = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.SECONDS)
        .build()

    fun configExists(): Boolean =
        chroot.execCapture("[ -f $CONFIG ] && echo yes").second.trim() == "yes"

    /** Writes authtoken + all tunnel definitions; `ngrok start --all` uses them. */
    fun writeConfig(authToken: String, tunnels: Map<String, Int>): Boolean {
        val yml = buildString {
            appendLine("version: \"2\"")
            appendLine("authtoken: ${authToken.trim()}")
            if (tunnels.isNotEmpty()) {
                appendLine("tunnels:")
                for ((name, port) in tunnels) {
                    appendLine("  $name:")
                    appendLine("    proto: http")
                    appendLine("    addr: $port")
                }
            }
        }
        val payload = Chroot.encode(yml)
        val hostPath = "${chroot.rootfs().trimEnd('/')}$CONFIG"
        return Root.exec(
            "mkdir -p ${Root.q(hostPath.substringBeforeLast('/'))} && " +
                "printf %s ${Root.q(payload)} | base64 -d > ${Root.q(hostPath)} && chmod 600 ${Root.q(hostPath)}",
        ).ok
    }

    fun addTunnel(name: String, port: Int, authToken: String): Boolean {
        val current = readTunnels()
        current[name] = port
        return writeConfig(authToken, current)
    }

    fun removeTunnel(name: String, authToken: String): Boolean {
        val current = readTunnels()
        current.remove(name)
        return writeConfig(authToken, current)
    }

    fun readTunnels(): LinkedHashMap<String, Int> {
        val out = linkedMapOf<String, Int>()
        val text = chroot.execCapture("cat $CONFIG 2>/dev/null").second
        var inTunnels = false
        var current: String? = null
        for (raw in text.lineSequence()) {
            val line = raw.trimEnd()
            if (line.startsWith("tunnels:")) { inTunnels = true; continue }
            if (!inTunnels) continue
            val indent = line.length - line.trimStart().length
            val trimmed = line.trim()
            if (indent <= 1 && trimmed.isNotEmpty() && !trimmed.startsWith("#")) break
            if (indent == 2 && trimmed.endsWith(":")) {
                current = trimmed.removeSuffix(":").trim()
            } else if (indent >= 4 && current != null && trimmed.startsWith("addr:")) {
                trimmed.substringAfter(':').trim().toIntOrNull()?.let { out[current] = it }
            }
        }
        return out
    }

    /** Reads the running agent's local API; no auth token required. */
    fun activeTunnels(): List<Tunnel> = runCatching {
        val body = http.newCall(
            Request.Builder().url("http://127.0.0.1:4040/api/tunnels").build(),
        ).execute().use { if (it.isSuccessful) it.body?.string().orEmpty() else return@runCatching emptyList() }
        val array = JSONObject(body).optJSONArray("tunnels") ?: return@runCatching emptyList()
        buildList {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val cfg = obj.optJSONObject("config")
                val addr = cfg?.optString("addr").orEmpty()
                val port = Regex(":(\\d+)").find(addr)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                add(Tunnel(obj.optString("name"), port, obj.optString("public_url").ifBlank { null }))
            }
        }
    }.getOrDefault(emptyList())

    fun daemonCommand(): String = "ngrok start --all --config $CONFIG"
}
