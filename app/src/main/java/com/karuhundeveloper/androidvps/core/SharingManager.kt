package com.karuhundeveloper.androidvps.core

import android.content.Context
import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File

/** One share exposed by Samba (and selectable as FileHome's root). */
data class ShareEntry(
    val key: String,
    val name: String,
    val path: String,
    val host: String?,      // path on Android; null when path already exists inside the chroot
    val readOnly: Boolean = false,
)

/**
 * Shared storage for Samba and FileBrowser Quantum.
 *
 * Both daemons run inside the chroot as root. Android paths that are not naturally visible
 * there (/storage/emulated/0, /) are bind-mounted into <rootfs><path> before the daemon
 * starts, and a single UID/GID (root:root) owns every file through both services.
 */
class SharingManager(private val ctx: Context, private val paths: Paths) {

    companion object {
        const val SAMBA_CONF = "/etc/samba/smb.conf"
        const val FILEHOME_DIR = "/opt/filehome"
        const val FILEHOME_BIN = "$FILEHOME_DIR/filebrowser"
        const val FILEHOME_CONF = "$FILEHOME_DIR/config.yaml"
        const val FILEHOME_LOG = "$FILEHOME_DIR/activity.log"
        const val SAMBA_PORT = 445
        const val FILEHOME_PORT = 8081
        const val FILEHOME_URL =
            "https://github.com/gtsteffaniak/filebrowser/releases/latest/download/linux-arm64-filebrowser"

        fun presets(): List<ShareEntry> = listOf(
            ShareEntry("root", "root", "/root", null),
            ShareEntry("sdcard", "sdcard", "/sdcard", "/storage/emulated/0"),
            ShareEntry("android", "android", "/mnt/android", "/", readOnly = true),
            ShareEntry("tmp", "tmp", "/data/local/tmp", "/data/local/tmp"),
        )
    }

    private val root get() = paths.rootfsPath.trimEnd('/')
    private fun inner(path: String) = root + path
    private val chroot get() = Chroot(paths)
    private val client = OkHttpClient()

    /** Idempotently bind-mounts host paths into the chroot for the enabled shares. */
    fun ensureBinds(entries: List<ShareEntry>): Result<Unit> = runCatching {
        val mounts = Root.readText("/proc/self/mounts").orEmpty()
        for (entry in entries) {
            val host = entry.host ?: continue
            val target = root + entry.path
            Root.mkdirs(target)
            val escaped = Regex.escape(target)
            val mounted = Regex("""\s${escaped}\s""").containsMatchIn(mounts)
            if (!mounted) {
                val bind = "mount --bind ${Root.q(host)} ${Root.q(target)}"
                val ro = if (entry.readOnly) " && mount -o remount,bind,ro ${Root.q(target)}" else ""
                val res = Root.exec("$bind$ro")
                if (!res.ok) error("Could not bind ${entry.host} → ${entry.path}: ${res.text}")
            }
        }
    }

    /** Writes smbd.conf and the Samba account password without putting the secret on argv. */
    fun configureSamba(entries: List<ShareEntry>, user: String, password: String): Result<Unit> =
        runCatching {
            if (user.isBlank() || password.isBlank()) error("Samba username and password are required")
            ensureBinds(entries).getOrThrow()
            val active = entries.filter { it.name.matches(Regex("[A-Za-z0-9_.-]+")) }
            if (active.isEmpty()) error("Enable at least one shared path")

            val conf = buildString {
                appendLine("[global]")
                appendLine("workgroup = WORKGROUP")
                appendLine("server string = AndroidVPS")
                appendLine("smb ports = $SAMBA_PORT")
                appendLine("security = user")
                appendLine("map to guest = Bad User")
                appendLine("unix extensions = no")
                appendLine("wide links = yes")
                appendLine("allow insecure wide links = yes")
                appendLine("follow symlinks = yes")
                appendLine("force user = root")
                appendLine("force group = root")
                appendLine("create mask = 0777")
                appendLine("directory mask = 0777")
                appendLine("log file = /var/log/samba/log.%m")
                appendLine("max log size = 1000")
                for (s in active) {
                    appendLine()
                    appendLine("[${s.name}]")
                    appendLine("path = ${s.path}")
                    appendLine("browsable = yes")
                    appendLine("writable = ${if (s.readOnly) "no" else "yes"}")
                    appendLine("read only = ${if (s.readOnly) "yes" else "no"}")
                    appendLine("guest ok = no")
                }
            }
            if (!Root.writeText(inner(SAMBA_CONF), conf, "600")) error("Could not write $SAMBA_CONF")

            val passB64 = Base64.encodeToString(password.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            val userQ = Root.q(user)
            val setup = """
                #!/bin/sh
                set -e
                PW=$(printf %s '$passB64' | base64 -d)
                id $userQ >/dev/null 2>&1 || useradd -m -s /bin/sh $userQ
                printf '%s\n%s\n' "${'$'}PW" "${'$'}PW" | smbpasswd -s -a $userQ || \
                  printf '%s\n%s\n' "${'$'}PW" "${'$'}PW" | smbpasswd -s $userQ
                chmod 700 /etc/samba
                chmod 600 /etc/samba/smbpasswd 2>/dev/null || true
            """.trimIndent()
            if (!Root.writeText(inner("/root/.avps/samba-pass.sh"), setup, "700")) {
                error("Could not stage Samba account script")
            }
            val res = Root.exec(
                "chroot ${Root.q(root)} /usr/bin/env PATH=/usr/sbin:/usr/bin:/sbin:/bin DEBIAN_FRONTEND=noninteractive /bin/sh /root/.avps/samba-pass.sh",
                30_000,
            )
            if (!res.ok) error("smbpasswd failed: ${res.text}")
        }

    /** Installs the Samba daemon inside the chroot. */
    fun installSamba(progress: (String) -> Unit = {}): Result<Unit> = runCatching {
        progress("Running apt-get update inside Debian…")
        val res = Root.exec(
            "DEBIAN_FRONTEND=noninteractive apt-get update -qq && " +
                "DEBIAN_FRONTEND=noninteractive apt-get install -y -qq samba",
            timeoutMs = 420_000,
        )
        if (!res.ok) error("apt install samba failed: ${res.text.takeLast(400)}")
        if (!Root.exists(inner("/usr/sbin/smbd"))) error("smbd not found after install")
        progress("samba package installed")
    }

    fun sambaInstalled(): Boolean = Root.exists(inner("/usr/sbin/smbd"))

    fun sambaCommand(): String = "/usr/sbin/smbd -D -s $SAMBA_CONF"

    /** Downloads the FileBrowser Quantum v2 arm64 binary and stages config.yaml. */
    fun installFileHome(
        rootPath: String,
        user: String,
        password: String,
        activityLog: Boolean,
        lanAccess: Boolean = false,
        progress: (String) -> Unit = {},
    ): Result<Unit> =
        runCatching {
            if (user.isBlank() || password.isBlank()) error("FileHome username and password are required")
            val presets = presets()
            val entry = presets.firstOrNull { it.path == rootPath }
            progress("Preparing shared folder $rootPath…")
            if (entry != null) ensureBinds(listOf(entry)).getOrThrow()
            else Root.mkdirs(inner(rootPath))

            val tmp = File(ctx.cacheDir, "filehome-arm64")
            progress("Downloading FileBrowser Quantum arm64 (~28 MB)…")
            client.newCall(Request.Builder().url(FILEHOME_URL).build()).execute().use { response ->
                if (!response.isSuccessful) error("Download failed: HTTP ${response.code}")
                val body = response.body ?: error("Empty download")
                tmp.outputStream().use { out -> body.byteStream().copyTo(out) }
            }
            if (tmp.length() < 1_000_000L) error("Downloaded binary is too small (${tmp.length()} bytes)")
            progress("Downloaded ${tmp.length() / 1_000_000} MB — copying into the chroot…")
            Root.mkdirs(inner(FILEHOME_DIR))
            if (!chroot.copyHostFile(tmp.path, FILEHOME_BIN)) error("Could not copy filebrowser into chroot")
            tmp.delete()
            if (!Root.chmod(inner(FILEHOME_BIN), "755")) error("Could not chmod filebrowser")
            progress("Writing config.yaml…")
            configureFileHome(rootPath, user, password, activityLog, lanAccess).getOrThrow()
            progress("FileHome binary and config ready")
        }

    fun configureFileHome(
        rootPath: String,
        user: String,
        password: String,
        activityLog: Boolean,
        lanAccess: Boolean = false,
    ): Result<Unit> =
        runCatching {
            fun yamlQuote(v: String): String =
                "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
            val qUser = yamlQuote(user)
            val qPass = yamlQuote(password)
            val qRoot = yamlQuote(rootPath)
            val conf = buildString {
                appendLine("http:")
                appendLine("  port: $FILEHOME_PORT")
                appendLine("  listen: \"${if (lanAccess) "0.0.0.0" else "127.0.0.1"}\"")
                appendLine("  baseURL: /")
                appendLine("server:")
                appendLine("  logging:")
                appendLine("    - levels: \"info|warning|error|debug\"")
                appendLine("      output: stdout")
                if (activityLog) {
                    appendLine("    - levels: \"info|warning|error\"")
                    appendLine("      output: $FILEHOME_LOG")
                }
                appendLine("  sources:")
                appendLine("    - path: $qRoot")
                appendLine("      name: vps")
                appendLine("      config:")
                appendLine("        defaultEnabled: true")
                appendLine("        defaultUserScope: /")
                appendLine("  database:")
                appendLine("    path: $FILEHOME_DIR/filebrowser.sqlite")
                appendLine("  cacheDir: /tmp/filehome-cache")
                appendLine("auth:")
                appendLine("  methods:")
                appendLine("    password:")
                appendLine("      enabled: true")
                appendLine("      adminUsername: $qUser")
                appendLine("      adminPassword: $qPass")
            }
            if (!Root.writeText(inner(FILEHOME_CONF), conf, "600")) error("Could not write $FILEHOME_CONF")
        }

    fun fileHomeInstalled(): Boolean = Root.exists(inner(FILEHOME_BIN))

    fun fileHomeCommand(): String = "$FILEHOME_BIN --config $FILEHOME_CONF"

    /**
     * Updates only `http.listen` in an existing config.yaml so the dashboard's baseURL and
     * credentials survive a LAN toggle. Returns success when there is no config yet.
     */
    fun ensureFileHomeListen(lanAccess: Boolean): Result<Unit> = runCatching {
        val path = inner(FILEHOME_CONF)
        val text = Root.readText(path) ?: return@runCatching
        val lines = text.lines().toMutableList()
        val httpIdx = lines.indexOfFirst { it.trimEnd() == "http:" }
        if (httpIdx < 0) error("FileHome config has no http section")
        val wanted = "  listen: \"${if (lanAccess) "0.0.0.0" else "127.0.0.1"}\""
        var end = httpIdx + 1
        while (end < lines.size && (lines[end].isBlank() || lines[end].first().isWhitespace())) end++
        val listenIdx = (httpIdx + 1 until end).firstOrNull {
            lines[it].trimStart().startsWith("listen:")
        }
        if (listenIdx != null) {
            if (lines[listenIdx] == wanted) return@runCatching
            lines[listenIdx] = wanted
        } else {
            lines.add(httpIdx + 1, wanted)
        }
        if (!Root.writeText(path, lines.joinToString("\n"), "600")) {
            error("Could not update $FILEHOME_CONF")
        }
    }

    /** Last lines of the FileHome activity log; the Telegram bot forwards access alerts from here. */
    fun activityLines(maxLines: Int = 30): List<String> =
        Root.readText(inner(FILEHOME_LOG))?.lines()?.takeLast(maxLines).orEmpty()
}
