package com.karuhundeveloper.androidvps.core

import java.net.InetSocketAddress
import java.net.Socket

/** A process that is actually alive, found by scanning /proc inside the root shell. */
data class RunningProc(val pid: Int, val cmd: String) {
    val name: String get() = cmd.substringBefore(' ').substringAfterLast('/')
}

/**
 * One snapshot of everything the UI reports as Installed / Stopped / Running.
 *
 * The source of truth is the filesystem, `/proc` and the kernel's listening sockets —
 * never SharedPreferences. A fresh install of the APK over an existing tree therefore
 * shows the real state on first launch, a tree started by `/data/adb/service.d` is
 * recognised as Running, and a daemon started by hand is seen even without a pid file.
 */
data class Probe(
    val ran: Boolean = false,
    val rootfsPath: String = RootfsStore.DEFAULT,
    val rootfsReady: Boolean = false,
    val osName: String? = null,
    val chrootPid: Int? = null,
    val servicePids: Map<String, Int> = emptyMap(),
    val portsUp: Set<Int> = emptySet(),
    val definitions: Set<String> = emptySet(),
    val flags: Map<String, Boolean> = emptyMap(),
    val phpVersions: List<String> = emptyList(),
    val nodeVersions: List<String> = emptyList(),
    val goVersions: List<String> = emptyList(),
    val pythonVersion: String? = null,
    val hermesVersion: String? = null,
    val nineRouterVersion: String? = null,
    val hermesBin: String? = null,
    val nineRouterBin: String? = null,
    val installedBins: Set<String> = emptySet(),
    val rebootAutostart: Boolean = false,
    val hasAppDemo: Boolean = false,
    val hasUsrLocalNode: Boolean = false,
    // ---- live process & socket truth ------------------------------------------------
    val procs: List<RunningProc> = emptyList(),
    /** listening port -> owning pid, resolved from /proc/net/tcp{,6} + /proc/<pid>/fd. */
    val portOwners: Map<Int, Int> = emptyMap(),
    val tailscaleVersion: String? = null,
    val tailscaledBin: String? = null,
    val ngrokVersion: String? = null,
    val paperVersion: String? = null,
    val javaVersion: String? = null,
    val aiPocketInstalled: Boolean = false,
) {
    val hasNginx get() = "nginx" in installedBins
    val hasSsh get() = "ssh" in installedBins
    val hasMariaDb get() = "mariadb" in installedBins
    val hasCaddy get() = "caddy" in installedBins
    val hasSupervisor get() = "supervisor" in installedBins
    val hasCron get() = "cron" in installedBins
    val hasPostgres get() = "postgres" in installedBins
    val hasTailscale get() = tailscaleVersion != null
    val hasNgrok get() = ngrokVersion != null
    val hasPaper get() = paperVersion != null

    /** Pid file alive with the expected process, or a matching process / listener. */
    fun isRunning(id: String): Boolean = isRunning(id, null)

    fun isRunning(id: String, port: Int?): Boolean = pidOf(id, port) != null

    /**
     * A pid only counts as the service when its cmdline matches that service. Without this,
     * any unrelated app listening on a well-known port (e.g. something else on 8080) makes
     * the service look Running and a Stop tap would kill the wrong process.
     */
    fun pidOf(id: String, port: Int? = null): Int? {
        fun matches(pid: Int): Boolean {
            val proc = procs.firstOrNull { it.pid == pid } ?: return false
            return id in ProcMatch.idsFor(proc.cmd)
        }
        servicePids[id]?.let { if (matches(it)) return it }
        val owner = (port ?: KnownPorts.portOf(id))?.let { portOwners[it] }
        if (owner != null && matches(owner)) return owner
        return procs.firstOrNull { id in ProcMatch.idsFor(it.cmd) }?.pid
    }

    fun isEnabled(id: String): Boolean = flags[id] == true
}

object KnownPorts {
    private val byId = mapOf(
        "nginx" to 8088,
        "caddy" to 8088,
        "aipocket" to 8080,
        "node" to 3000,
        "mariadb" to 3306,
        "postgres" to 5432,
        "ssh" to 2222,
        "hermes" to 8642,
        "9router" to 20128,
        "ngrok" to 4040,
    )

    fun portOf(id: String): Int? = byId[id]

    fun all(): Set<Int> = byId.values.toSet()
}

/** Maps a cmdline to the service ids it can belong to. Used for manual-start detection. */
object ProcMatch {
    private val patterns: List<Pair<String, Regex>> = listOf(
        "nginx" to Regex("(^|/)nginx(\\s|$)|nginx: (master|worker)"),
        "php" to Regex("php-fpm"),
        "node" to Regex("server\\.js"),
        "mariadb" to Regex("mariadbd|mysqld"),
        "postgres" to Regex("postgres"),
        "ssh" to Regex("(^|/)sshd(\\s|$)"),
        "supervisord" to Regex("supervisord"),
        "cron" to Regex("(^|/)(cron|crond)(\\s|$)"),
        "hermes" to Regex("hermes"),
        "9router" to Regex("9router"),
        "tunnel" to Regex("cloudflared"),
        "tailscaled" to Regex("tailscaled"),
        "ngrok" to Regex("(^|/)ngrok(\\s|$)"),
        "paper" to Regex("paper.*\\.jar|papermc|io\\.papermc"),
        "samba" to Regex("(^|/)(smbd|nmbd)(\\s|$)"),
        "filehome" to Regex("(^|/)filebrowser(\\s|$)"),
        "aipocket" to Regex("dev-server\\.py"),
    )

    fun idsFor(cmd: String): Set<String> {
        val lower = cmd.lowercase()
        if (lower.contains("androidvps") || lower.contains("hermes-agent/venv") && lower.contains("pip")) return emptySet()
        // tmux is a shared server: its argv names the first session (e.g. 9router) but killing it
        // would take down every other session hosted in it (hermes, tailscale, AI Pocket).
        if (Regex("(^|/)tmux(\\s|$)").containsMatchIn(lower)) return emptySet()
        return patterns.filter { it.second.containsMatchIn(lower) }.map { it.first }.toSet()
    }
}

class Prober(private val paths: Paths) {

    fun probe(): Probe {
        if (!Root.hasShell()) return Probe(rootfsPath = paths.rootfsPath)
        val rootfs = paths.rootfsPath
        val result = Root.exec(probeScript(rootfs))
        if (!result.ok) return Probe(rootfsPath = rootfs)

        val ready = result.value("ready") == "1"

        val flags = linkedMapOf<String, Boolean>()
        val servicePids = linkedMapOf<String, Int>()
        val definitions = mutableSetOf<String>()
        val bins = mutableSetOf<String>()
        val php = mutableListOf<String>()
        val node = mutableListOf<String>()
        val go = mutableListOf<String>()
        val procs = mutableListOf<RunningProc>()
        val inodePorts = mutableMapOf<Long, Int>()
        val inodeOwner = mutableMapOf<Long, Int>()

        for (line in result.lines) {
            val key = line.substringBefore('=', "")
            val value = line.substringAfter('=', "").trim()
            if (key.isEmpty()) continue
            when {
                key == "pid" || key.startsWith("pid.") ->
                    value.toIntOrNull()?.let { pid -> servicePids[key.removePrefix("pid.")] = pid }
                key == "chroot" -> Unit
                key.startsWith("def.") -> definitions += key.removePrefix("def.")
                key.startsWith("flag.") -> flags[key.removePrefix("flag.")] = value == "1"
                key.startsWith("has.") -> bins += key.removePrefix("has.")
                key == "rt.php" -> if (value.isNotEmpty()) php += value
                key == "rt.node" -> if (value.isNotEmpty()) node += value
                key == "rt.go" -> if (value.isNotEmpty()) go += value
                key.startsWith("proc.") -> {
                    val pid = key.removePrefix("proc.").toIntOrNull()
                    if (pid != null && value.isNotEmpty()) procs += RunningProc(pid, value)
                }
                key.startsWith("listen.") -> {
                    val port = key.removePrefix("listen.").toIntOrNull()
                    val inode = value.toLongOrNull()
                    if (port != null && inode != null) inodePorts[inode] = port
                }
                key.startsWith("sock.") -> {
                    val inode = key.removePrefix("sock.").toLongOrNull()
                    val pid = value.toIntOrNull()
                    if (inode != null && pid != null) inodeOwner[inode] = pid
                }
            }
        }

        val portOwners = linkedMapOf<Int, Int>()
        for ((inode, port) in inodePorts) {
            inodeOwner[inode]?.let { portOwners[port] = it }
        }

        val portsUp = portOwners.keys + fallbackConnect(portOwners.keys)

        return Probe(
            ran = true,
            rootfsPath = rootfs,
            rootfsReady = ready,
            osName = result.value("os"),
            chrootPid = result.value("chroot")?.toIntOrNull(),
            servicePids = servicePids,
            portsUp = portsUp,
            definitions = definitions,
            flags = flags,
            phpVersions = php.sorted(),
            nodeVersions = node.sortedBy { it.toDoubleOrNull() ?: 0.0 },
            goVersions = go.sorted(),
            pythonVersion = result.value("python")?.ifBlank { null },
            hermesVersion = result.value("hermes")?.ifBlank { null },
            nineRouterVersion = result.value("ninrouter")?.ifBlank { null },
            hermesBin = result.value("hermesbin")?.ifBlank { null },
            nineRouterBin = result.value("ninebin")?.ifBlank { null },
            installedBins = bins,
            rebootAutostart = result.value("boot") == "1",
            hasAppDemo = result.value("appdemo") == "1",
            hasUsrLocalNode = result.value("nodeusrlocal") == "1",
            procs = procs,
            portOwners = portOwners,
            tailscaleVersion = result.value("tailscale")?.ifBlank { null },
            tailscaledBin = result.value("tailscaledbin")?.ifBlank { null },
            ngrokVersion = result.value("ngrok")?.ifBlank { null },
            paperVersion = result.value("paper")?.ifBlank { null },
            javaVersion = result.value("java")?.ifBlank { null },
            aiPocketInstalled = result.value("aipocket") == "1",
        )
    }

    /** Fallback only for services whose owner could not be mapped (permission quirks). */
    private fun fallbackConnect(known: Set<Int>): Set<Int> =
        KnownPorts.all().filter { port ->
            port !in known && runCatching {
                Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 250) }
                true
            }.getOrDefault(false)
        }.toSet()

    private fun probeScript(rootfs: String): String {
        val r = Root.q(rootfs)
        val v = Root.q("$rootfs/etc/vps")
        return """
            R=$r
            V=$v
            [ -f "${'$'}R/etc/os-release" ] && [ -x "${'$'}R/bin/bash" ] && echo "ready=1"
            [ -f "${'$'}R/etc/os-release" ] && echo "os=$(sed -n 's/^PRETTY_NAME=//p' "${'$'}R/etc/os-release" 2>/dev/null | head -n1 | tr -d '\"')"
            CPID=$(cat "${'$'}V/chroot.pid" 2>/dev/null)
            [ -n "${'$'}CPID" ] && [ -d "/proc/${'$'}CPID" ] && echo "chroot=${'$'}CPID"
            [ -f "${'$'}V/autostart.enabled" ] && echo "boot=1"
            for f in "${'$'}V"/run/*.pid; do
              [ -f "${'$'}f" ] || continue
              id=${'$'}{f##*/}; id=${'$'}{id%.pid}
              pid=$(cat "${'$'}f" 2>/dev/null)
              [ -n "${'$'}pid" ] && [ -d "/proc/${'$'}pid" ] && echo "pid.${'$'}id=${'$'}pid"
            done
            for f in "${'$'}V"/services.d/*.sh; do
              [ -f "${'$'}f" ] || continue
              id=${'$'}{f##*/}; echo "def.${'$'}{id%.sh}=1"
            done
            if [ -f "${'$'}V/services.conf" ]; then
              while IFS='=' read -r k val; do
                case "${'$'}k" in ''|'#'*) continue;; esac
                [ "${'$'}val" = "1" ] && echo "flag.${'$'}k=1" || echo "flag.${'$'}k=0"
              done < "${'$'}V/services.conf"
            fi
            [ -x "${'$'}R/usr/sbin/nginx" ] && echo "has.nginx=1"
            [ -x "${'$'}R/usr/sbin/sshd" ] && echo "has.ssh=1"
            [ -x "${'$'}R/usr/sbin/mariadbd" ] && echo "has.mariadb=1"
            [ -x "${'$'}R/usr/local/bin/caddy" ] && echo "has.caddy=1"
            [ -x "${'$'}R/usr/bin/supervisord" ] && echo "has.supervisor=1"
            { [ -x "${'$'}R/usr/sbin/cron" ] || [ -x "${'$'}R/usr/bin/cron" ]; } && echo "has.cron=1"
            for f in "${'$'}R"/var/lib/postgresql/*/main/PG_VERSION; do
              [ -f "${'$'}f" ] && echo "has.postgres=1"
            done
            [ -f "${'$'}R/root/app/server.js" ] && echo "appdemo=1"
            [ -f "${'$'}R/root/ai-pocket/dev-server.py" ] && echo "aipocket=1"
            [ -x "${'$'}R/usr/local/bin/node" ] && echo "nodeusrlocal=1"
            for d in "${'$'}R"/etc/php/*/; do
              [ -f "${'$'}d/fpm/php-fpm.conf" ] || continue
              echo "rt.php=$(basename "${'$'}d")"
            done
            for d in "${'$'}R"/root/.nvm/versions/node/*/; do
              [ -x "${'$'}d/bin/node" ] || continue
              n=$(basename "${'$'}d"); echo "rt.node=${'$'}{n#v}"
            done
            for d in "${'$'}R"/root/.gvm/versions/go*/; do
              [ -x "${'$'}d/bin/go" ] || continue
              n=$(basename "${'$'}d"); echo "rt.go=${'$'}{n#go}"
            done
            if [ -f "${'$'}R/root/.avps/python.version" ]; then
              echo "python=$(head -n1 "${'$'}R/root/.avps/python.version" 2>/dev/null)"
            elif [ -x "${'$'}R/usr/bin/python3" ]; then
              echo "python=system"
            fi
            for p in /opt/hermes/venv/bin/hermes /usr/local/bin/hermes /root/.local/bin/hermes /root/.hermes/hermes-agent/venv/bin/hermes; do
              { [ -x "${'$'}R${'$'}p" ] || [ -L "${'$'}R${'$'}p" ]; } || continue
              v=${'$'}(head -n1 "${'$'}R/opt/hermes/.hermes_version" 2>/dev/null)
              echo "hermes=${'$'}{v:-manual}"; echo "hermesbin=${'$'}p"; break
            done
            for f in "${'$'}R"/usr/local/bin/9router "${'$'}R"/usr/bin/9router "${'$'}R"/root/.npm-global/bin/9router "${'$'}R"/root/.nvm/versions/node/*/bin/9router; do
              { [ -x "${'$'}f" ] || [ -L "${'$'}f" ]; } || continue
              v=${'$'}(head -n1 "${'$'}R/opt/9router/.9router_version" 2>/dev/null)
              rel=${'$'}{f#${'$'}R}; echo "ninrouter=${'$'}{v:-manual}"; echo "ninebin=${'$'}rel"; break
            done
            # optional extras managed by the app
            for p in /usr/local/bin/tailscale /usr/bin/tailscale; do
              { [ -x "${'$'}R${'$'}p" ] || [ -L "${'$'}R${'$'}p" ]; } || continue
              v=${'$'}(head -n1 "${'$'}R/opt/tailscale/.tailscale_version" 2>/dev/null)
              echo "tailscale=${'$'}{v:-manual}"; echo "tailscaledbin=${'$'}p"; break
            done
            for p in /usr/local/bin/ngrok /usr/bin/ngrok; do
              { [ -x "${'$'}R${'$'}p" ] || [ -L "${'$'}R${'$'}p" ]; } || continue
              v=${'$'}(head -n1 "${'$'}R/opt/ngrok/.ngrok_version" 2>/dev/null)
              echo "ngrok=${'$'}{v:-manual}"; break
            done
            if [ -d "${'$'}R/opt/papermc" ]; then
              v=${'$'}(head -n1 "${'$'}R/opt/papermc/.paper_version" 2>/dev/null)
              echo "paper=${'$'}{v:-manual}"
            fi
            if [ -x "${'$'}R/usr/bin/java" ]; then
              echo "java=$("${'$'}R/usr/bin/java" -version 2>&1 | head -n1 | awk '{print ${'$'}3}' | tr -d '\"')"
            fi
            # live processes: every process whose /proc/<pid>/root points at this rootfs
            PSF=/data/local/tmp/.avps-ps-${'$'}${'$'}.txt
            CHP=/data/local/tmp/.avps-chp-${'$'}${'$'}.txt
            ps -A -o PID,ARGS > "${'$'}PSF" 2>/dev/null
            ls -l /proc/[0-9]*/root 2>/dev/null | awk -v r="${'$'}R" '${'$'}NF==r {
              s=${'$'}0; sub(/^.*\/proc\//,"",s); sub(/\/root.*${'$'}/,"",s); print s
            }' > "${'$'}CHP"
            awk 'NR==FNR { keep[${'$'}1]=1; next }
                 (${'$'}1 in keep) { p=${'$'}1; ${'$'}1=""; sub(/^ /,""); print "proc." p "=" ${'$'}0 }' "${'$'}CHP" "${'$'}PSF"
            PIDS=${'$'}(cat "${'$'}CHP" 2>/dev/null)
            rm -f "${'$'}PSF" "${'$'}CHP"
            # listening sockets -> inode
            for f in /proc/net/tcp /proc/net/tcp6; do
              [ -r "${'$'}f" ] || continue
              tail -n +2 "${'$'}f" | while read -r sl loc rem st q tr rt uid to inode rest; do
                [ "${'$'}st" = "0A" ] || continue
                p=${'$'}((16#${'$'}{loc##*:}))
                echo "listen.${'$'}p=${'$'}inode"
              done
            done
            # socket inode -> pid, only for the processes we matched above
            for p in ${'$'}PIDS; do
              ls -l /proc/${'$'}p/fd 2>/dev/null | awk -v p=${'$'}p '
                /socket:\[/ {
                  s=${'$'}0; sub(/^.*socket:\[/, "", s); sub(/\].*${'$'}/, "", s)
                  print "sock." s "=" p
                }'
            done
            echo "done=1"
        """.trimIndent()
    }
}
