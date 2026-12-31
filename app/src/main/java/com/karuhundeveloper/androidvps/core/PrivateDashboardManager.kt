package com.karuhundeveloper.androidvps.core

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** One application card shown inside the One-Gate Private Dashboard. */
data class PrivateDashboardCard(
    val id: String,
    val name: String,
    val description: String,
    val subPath: String,
    val port: Int,
    val enabled: Boolean = true,
    /** true strips the card sub-path before proxying; FileBrowser needs the path kept. */
    val stripPrefix: Boolean = true,
)

data class PrivateDashboardConfig(
    val secretPath: String = "/home",
    val enabled: Boolean = true,
    val username: String = "root",
    val cards: List<PrivateDashboardCard> = defaultCards(),
) {
    companion object {
        fun defaultCards(): List<PrivateDashboardCard> = listOf(
            PrivateDashboardCard(
                id = "files",
                name = "Files",
                description = "FileBrowser Quantum on the local filesystem",
                subPath = "/files",
                port = 8081,
                enabled = true,
                stripPrefix = false,
            ),
            PrivateDashboardCard(
                id = "app2",
                name = "App 2",
                description = "Internal Node API demo on localhost:3010",
                subPath = "/app2",
                port = 3010,
                enabled = true,
                stripPrefix = true,
            ),
        )
    }
}

data class PrivateDashboardStatus(
    val config: PrivateDashboardConfig,
    val tinyauthRunning: Boolean,
    val nginxRunning: Boolean,
) {
    val gateOn: Boolean get() = config.enabled && tinyauthRunning && nginxRunning
}

/**
 * Manages the One-Gate Private Dashboard (Tinyauth on 127.0.0.1:3000 + NGINX on
 * 127.0.0.1:8088). All configuration lives in SharedPreferences; every mutation regenerates
 * the NGINX config + dashboard HTML, validates with `nginx -t`, and reloads NGINX with HUP so
 * existing sessions stay alive.
 */
class PrivateDashboardManager(
    private val ctx: Context,
    private val paths: Paths,
    private val chroot: Chroot,
    private val settings: Settings = Settings(ctx),
) {
    companion object {
        const val PREFS = "avps_private_dashboard"
        const val TINYAUTH_PORT = 3000
        const val NGINX_PORT = 8088
        const val PUBLIC_PORT = 8443
        const val TINYAUTH_SERVICE = "tinyauth"
        const val NGINX_SERVICE = "nginx"

        const val NGINX_CONF = "/etc/nginx/sites-available/default"
        const val PROTECT_SNIPPET = "/etc/nginx/snippets/tinyauth-protect.conf"
        const val REWRITE_SNIPPET = "/etc/nginx/snippets/tinyauth-rewrite.conf"
        const val INDEX_HTML = "/var/www/private-dashboard/index.html"
        const val TINYAUTH_ENV = "/etc/tinyauth/tinyauth.env"
        const val CREDENTIALS = "/root/.avps/tinyauth-credentials.txt"

        private const val KEY_SECRET = "secret_path_v1"
        private const val KEY_ENABLED = "enabled_v1"
        private const val KEY_CARDS = "cards_v1"
        private const val KEY_USERNAME = "username_v1"
        private const val KEY_INIT = "initialized_v1"

        private val RESERVED = listOf(
            "/api", "/login", "/logout", "/totp", "/forgot-password", "/unauthorized",
            "/error", "/continue", "/authorize", "/oidc", "/assets", "/resources",
            "/favicon.ico", "/site.webmanifest", "/apple-touch-icon.png", "/__tinyauth",
        )
    }

    private val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val root get() = paths.rootfsPath.trimEnd('/')
    private fun host(inner: String) = root + inner

    fun normalizePath(raw: String): String? {
        var p = raw.trim()
        if (p.isEmpty()) return null
        if (!p.startsWith("/")) p = "/$p"
        while (p.length > 1 && p.endsWith("/")) p = p.dropLast(1)
        if (p == "/") return null
        if (!Regex("^/[A-Za-z0-9._~-]+(/[A-Za-z0-9._~-]+)*$").matches(p)) return null
        return p
    }

    fun newCardId(): String = UUID.randomUUID().toString().take(8)

    /** Reads persisted configuration, initializing from the existing chroot config once. */
    suspend fun loadConfig(): PrivateDashboardConfig = withContext(Dispatchers.IO) {
        val cfg = readPrefs()
        if (!prefs.getBoolean(KEY_INIT, false)) {
            val secret = if (prefs.contains(KEY_SECRET)) cfg.secretPath else deriveSecretPath()
            val username = if (prefs.contains(KEY_USERNAME)) cfg.username else deriveUsername()
            val initialized = cfg.copy(secretPath = secret, username = username)
            persist(initialized)
            initialized
        } else {
            cfg
        }
    }

    private fun deriveSecretPath(): String {
        val text = Root.readText(host(NGINX_CONF)).orEmpty()
        val found = Regex("""set [${'$'}]avps_prefix "([^"]+)""" + "\"").find(text)?.groupValues?.get(1)
        return normalizePath(found ?: "") ?: "/home"
    }

    private fun deriveUsername(): String {
        val text = Root.readText(host(TINYAUTH_ENV)).orEmpty()
        val line = text.lines().firstOrNull { it.startsWith("TINYAUTH_AUTH_USERS=") }
        val value = line?.substringAfter("=")?.trim()?.trim('\'', '"').orEmpty()
        return value.substringBefore(':').takeIf { it.isNotBlank() } ?: "root"
    }

    private fun readPrefs(): PrivateDashboardConfig {
        val secret = normalizePath(prefs.getString(KEY_SECRET, "/home") ?: "/home") ?: "/home"
        val enabled = prefs.getBoolean(KEY_ENABLED, true)
        val username = prefs.getString(KEY_USERNAME, "root")?.takeIf { it.isNotBlank() } ?: "root"
        val cards = if (prefs.contains(KEY_CARDS)) {
            parseCards(prefs.getString(KEY_CARDS, "[]") ?: "[]")
        } else {
            PrivateDashboardConfig.defaultCards()
        }
        return PrivateDashboardConfig(secret, enabled, username, cards)
    }

    private fun parseCards(raw: String): List<PrivateDashboardCard> = runCatching {
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id").ifBlank { continue }
                val path = normalizePath(o.optString("subPath")) ?: continue
                val port = o.optInt("port", 0)
                if (port !in 1..65535) continue
                add(
                    PrivateDashboardCard(
                        id = id,
                        name = o.optString("name").trim().ifBlank { "App" }.take(60),
                        description = o.optString("description").trim().take(160),
                        subPath = path,
                        port = port,
                        enabled = o.optBoolean("enabled", true),
                        stripPrefix = o.optBoolean("stripPrefix", true),
                    ),
                )
            }
        }
    }.getOrDefault(emptyList())

    private fun persist(cfg: PrivateDashboardConfig) {
        val arr = JSONArray()
        for (c in cfg.cards) {
            arr.put(
                JSONObject()
                    .put("id", c.id)
                    .put("name", c.name)
                    .put("description", c.description)
                    .put("subPath", c.subPath)
                    .put("port", c.port)
                    .put("enabled", c.enabled)
                    .put("stripPrefix", c.stripPrefix),
            )
        }
        prefs.edit()
            .putString(KEY_SECRET, cfg.secretPath)
            .putBoolean(KEY_ENABLED, cfg.enabled)
            .putString(KEY_USERNAME, cfg.username)
            .putString(KEY_CARDS, arr.toString())
            .putBoolean(KEY_INIT, true)
            .apply()
    }

    fun validateCard(
        cards: List<PrivateDashboardCard>,
        editingId: String?,
        name: String,
        description: String,
        subPath: String,
        port: Int,
    ): Result<Pair<String, String>> = runCatching {
        val cleanName = name.trim()
        check(cleanName.isNotEmpty()) { "Card name is required" }
        val path = normalizePath(subPath) ?: error("Sub-path must look like /app (letters, digits, . _ ~ -)")
        val lower = path.lowercase()
        for (reserved in RESERVED) {
            if (lower == reserved || lower.startsWith("$reserved/")) {
                error("Sub-path $path is reserved by the gate")
            }
        }
        if (cards.any { it.id != editingId && it.subPath.equals(path, ignoreCase = true) }) {
            error("Sub-path $path is already used by another card")
        }
        check(port in 1..65535) { "Port must be between 1 and 65535" }
        check(port != NGINX_PORT) { "Port $NGINX_PORT is reserved for the dashboard gate" }
        check(port != FunnelProxyManager.PROXY_PORT) { "Port ${FunnelProxyManager.PROXY_PORT} is reserved for the Funnel proxy" }
        val cleanDesc = description.trim().take(160)
        path to cleanDesc
    }

    fun validateSecretPath(raw: String): String =
        normalizePath(raw) ?: error("Secret path must look like /home (letters, digits, . _ ~ -)")

    /** Validates and writes config files; persists prefs only after nginx -t passes. */
    suspend fun applyConfig(candidate: PrivateDashboardConfig): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val secret = validateSecretPath(candidate.secretPath)
            val cfg = candidate.copy(secretPath = secret)
            val publicHost = resolvePublicHost()
                ?: error("Could not determine the Tailscale public host")
            applyFiles(cfg, publicHost)
        }
    }

    /** Full change: write files safely, validate, reload NGINX, then persist preferences. */
    suspend fun updateConfig(candidate: PrivateDashboardConfig): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val secret = validateSecretPath(candidate.secretPath)
            val cfg = candidate.copy(secretPath = secret)
            val publicHost = resolvePublicHost()
                ?: error("Could not determine the Tailscale public host")
            applyFiles(cfg, publicHost)
            persist(cfg)
            publicHost
        }
    }

    private fun applyFiles(cfg: PrivateDashboardConfig, publicHost: String): String {
        check(Root.exists(host("/usr/local/bin/tinyauth"))) {
            "Tinyauth is not installed yet. Run private-dashboard.sh first."
        }
        val oldEnv = Root.readText(host(TINYAUTH_ENV))
            ?: error("Tinyauth config $TINYAUTH_ENV is missing. Run private-dashboard.sh first.")

        val files = linkedMapOf(
            NGINX_CONF to generateNginx(cfg, publicHost),
            PROTECT_SNIPPET to generateProtectSnippet(),
            REWRITE_SNIPPET to generateRewriteSnippet(cfg.secretPath),
            INDEX_HTML to generateIndexHtml(cfg),
        )
        val backups = files.keys.associateWith { Root.readText(host(it)) }

        fun restore() {
            for ((path, old) in backups) {
                if (old == null) {
                    Root.exec("rm -f ${Root.q(host(path))}")
                } else {
                    Root.writeText(host(path), old, "644")
                }
            }
        }

        val linked = chroot.execCapture(
            "mkdir -p /etc/nginx/sites-enabled /etc/nginx/sites-available /etc/nginx/snippets /var/www/private-dashboard && " +
                "ln -sfn /etc/nginx/sites-available/default /etc/nginx/sites-enabled/default",
            8_000,
        )
        if (linked.first != 0) {
            error("Could not prepare NGINX directories: ${tail(linked.second)}")
        }

        for ((path, content) in files) {
            if (!Root.writeText(host(path), content, "644")) {
                restore()
                error("Could not write $path")
            }
        }

        val test = chroot.execCapture("/usr/sbin/nginx -t 2>&1", 15_000)
        if (test.first != 0) {
            restore()
            error("NGINX rejected the config: ${tail(test.second)}")
        }

        val origin = "https://$publicHost"
        val newEnv = replaceLine(oldEnv, "TINYAUTH_APPURL=", "TINYAUTH_APPURL='$origin'")
        val envChanged = newEnv != oldEnv
        if (envChanged && !Root.writeText(host(TINYAUTH_ENV), newEnv, "600")) {
            restore()
            error("Could not update Tinyauth env")
        }

        val credsOld = Root.readText(host(CREDENTIALS))
        if (credsOld != null) {
            val url = "$origin${cfg.secretPath}/"
            val credsNew = replaceLine(credsOld, "url:", "url: $url")
            if (credsNew != credsOld) Root.writeText(host(CREDENTIALS), credsNew, "600")
        }

        val running = readServiceStatus()
        if (envChanged && running.first) {
            val restart = chroot.execCapture("/etc/vps/ctl.sh restart tinyauth", 20_000)
            if (restart.first != 0 || !readServiceStatus().first) {
                error("Tinyauth did not restart with the updated URL: ${tail(restart.second)}")
            }
        }
        if (running.second) {
            val reload = chroot.execCapture("/usr/sbin/nginx -s reload 2>&1", 10_000)
            if (reload.first != 0) {
                error("Config passed nginx -t but reload failed: ${tail(reload.second)}")
            }
        }
        Root.writeText(host("/etc/avps/private-dashboard/ui.managed"), "Managed by AndroidVPS UI\n", "644")
        return publicHost
    }

    suspend fun setGateEnabled(enabled: Boolean): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val current = loadConfig()
            val candidate = current.copy(enabled = enabled)
            val publicHost = resolvePublicHost()
                ?: error("Could not determine the Tailscale public host")
            applyFiles(candidate, publicHost)
            if (enabled) {
                check(Root.exists(host("/usr/local/bin/tinyauth"))) {
                    "Tinyauth is not installed yet. Run private-dashboard.sh first."
                }
                setServiceFlag(TINYAUTH_SERVICE, true)
                setServiceFlag(NGINX_SERVICE, true)
                val res = chroot.execCapture(
                    "/etc/vps/ctl.sh start tinyauth; /etc/vps/ctl.sh start nginx; sleep 1; " +
                        "/etc/vps/ctl.sh status tinyauth; /etc/vps/ctl.sh status nginx",
                    25_000,
                )
                val st = readServiceStatus()
                check(st.first && st.second) {
                    "Gate services did not start: ${tail(res.second)}"
                }
                persist(candidate)
                "Gate enabled on https://$publicHost${candidate.secretPath}/"
            } else {
                setServiceFlag(TINYAUTH_SERVICE, false)
                setServiceFlag(NGINX_SERVICE, false)
                val res = chroot.execCapture(
                    "/etc/vps/ctl.sh stop nginx; /etc/vps/ctl.sh stop tinyauth",
                    20_000,
                )
                val st = readServiceStatus()
                check(!st.first && !st.second) {
                    "Gate services are still running: ${tail(res.second)}"
                }
                persist(candidate)
                "Gate disabled. Tinyauth and NGINX 8088 are stopped."
            }
        }
    }

    suspend fun changeCredentials(rawUser: String, password: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val user = rawUser.trim()
            check(Regex("^[A-Za-z0-9._-]{1,64}$").matches(user)) {
                "Username may only contain letters, digits, dot, underscore, hyphen"
            }
            check(password.length >= 4) { "Password must be at least 4 characters" }
            check(Root.exists(host("/usr/local/bin/tinyauth"))) {
                "Tinyauth is not installed yet. Run private-dashboard.sh first."
            }
            val res = chroot.execCapture(
                "NO_COLOR=1 /usr/local/bin/tinyauth user create --username ${Root.q(user)} " +
                    "--password ${Root.q(password)} 2>&1",
                15_000,
            )
            val clean = res.second.replace(Regex("\u001B\\[[0-9;]*[mK]"), "")
            val line = clean.lines().map { it.trim() }
                .firstOrNull { it.contains("TINYAUTH_AUTH_USERS=") }
                ?.substringAfter("TINYAUTH_AUTH_USERS=")
                ?.trim()
                ?.trim('\'', '"')
                ?: error("Could not generate bcrypt hash: ${tail(clean)}")
            check(line.contains(":") && line.contains("\$2")) {
                "Unexpected hash output from tinyauth: ${line.take(40)}"
            }
            val envOld = Root.readText(host(TINYAUTH_ENV))
                ?: error("Tinyauth env is missing")
            val envNew = replaceLine(envOld, "TINYAUTH_AUTH_USERS=", "TINYAUTH_AUTH_USERS='$line'")
            check(Root.writeText(host(TINYAUTH_ENV), envNew, "600")) { "Could not write Tinyauth env" }

            val credsOld = Root.readText(host(CREDENTIALS)).orEmpty()
            val credsBase = if (credsOld.isBlank()) "url: https://${resolvePublicHost() ?: "<domain>"}:$PUBLIC_PORT${loadConfig().secretPath}/\n" else credsOld
            val withUser = replaceLine(credsBase, "username:", "username: $user")
            val withPass = replaceLine(withUser, "password:", "password: $password")
            Root.writeText(host(CREDENTIALS), withPass, "600")

            val cfg = loadConfig()
            persist(cfg.copy(username = user))

            if (readServiceStatus().first) {
                val restart = chroot.execCapture("/etc/vps/ctl.sh restart tinyauth", 20_000)
                check(readServiceStatus().first) {
                    "Tinyauth did not restart: ${tail(restart.second)}"
                }
            }
            Unit
        }
    }

    suspend fun status(): PrivateDashboardStatus = withContext(Dispatchers.IO) {
        val cfg = loadConfig()
        val (tinyauth, nginx) = readServiceStatus()
        PrivateDashboardStatus(cfg, tinyauth, nginx)
    }

    private fun readServiceStatus(): Pair<Boolean, Boolean> {
        val script = "for id in $TINYAUTH_SERVICE $NGINX_SERVICE; do " +
            "p=\$(cat ${Root.q(host("/etc/vps/run"))}/\$id.pid 2>/dev/null); " +
            "if [ -n \"\$p\" ] && [ -d /proc/\$p ]; then echo \"\$id=1\"; else echo \"\$id=0\"; fi; done"
        val result = Root.exec(script)
        fun on(id: String) = result.value(id) == "1"
        return on(TINYAUTH_SERVICE) to on(NGINX_SERVICE)
    }

    private fun setServiceFlag(id: String, on: Boolean) {
        val path = host("/etc/vps/services.conf")
        val old = Root.readText(path) ?: return
        val new = replaceLine(old, "$id=", "$id=${if (on) 1 else 0}")
        Root.writeText(path, new, "644")
    }

    private fun replaceLine(text: String, prefix: String, newLine: String): String {
        val lines = text.split("\n").toMutableList()
        val idx = lines.indexOfFirst { it.startsWith(prefix) }
        if (idx >= 0) lines[idx] = newLine else lines.add(newLine)
        while (lines.isNotEmpty() && lines.last().isEmpty()) lines.removeAt(lines.size - 1)
        return lines.joinToString("\n") + "\n"
    }

    private fun tail(text: String): String {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        return lines.takeLast(4).joinToString(" · ").take(400)
    }

    private fun resolvePublicHost(): String? {
        val cmd = "SOCK=\$(ls /run/tailscale*.sock /var/run/tailscale*.sock 2>/dev/null | head -n1); " +
            "[ -n \"\$SOCK\" ] || SOCK=/run/tailscale/tailscaled.sock; " +
            "/usr/local/bin/tailscale --socket=\"\$SOCK\" status --json 2>/dev/null | " +
            "python3 -c 'import json,sys; d=json.load(sys.stdin); print((d.get(\"Self\") or {}).get(\"DNSName\",\"\").rstrip(\".\"))' 2>/dev/null"
        val (_, out) = chroot.execCapture(cmd, 10_000)
        val fromTs = out.lines().map { it.trim() }
            .firstOrNull { it.isNotBlank() && !it.contains(' ') && it.contains('.') }
        if (fromTs != null) return canonicalHost(fromTs)
        val env = Root.readText(host(TINYAUTH_ENV)).orEmpty()
        val appUrl = env.lines().firstOrNull { it.startsWith("TINYAUTH_APPURL=") }
            ?.substringAfter("=")?.trim()?.trim('\'', '"')
        val fromEnv = appUrl?.removePrefix("https://")?.substringBefore('/')?.takeIf { it.isNotBlank() }
        return fromEnv?.let(::canonicalHost)
    }

    private fun canonicalHost(raw: String): String {
        val h = raw.trim().removePrefix("https://").removePrefix("http://").trimEnd('/')
        return if (h.contains(':')) h else "$h:$PUBLIC_PORT"
    }

    private fun generateProtectSnippet(): String = """
        # Tinyauth forward-auth gate. Include inside every protected location.
        auth_request /__tinyauth;
        auth_request_set ${'$'}ty_user ${'$'}upstream_http_remote_user;
        auth_request_set ${'$'}ty_url ${'$'}upstream_http_x_tinyauth_location;
        error_page 401 403 = @ty_denied;
    """.trimIndent() + "\n"

    private fun generateRewriteSnippet(prefix: String): String {
        val p = prefix
        val rules = """
sub_filter_once off;
sub_filter_types text/css text/javascript application/javascript application/json application/manifest+json;
# Match a quote/backtick before root paths so /api/user/login is not rewritten
# into /api/user/home/login by the /login rule.
sub_filter '`/api/' '`$p/api/';
sub_filter '"/api/' '"$p/api/';
sub_filter '`/login' '`$p/login';
sub_filter '"/login' '"$p/login';
sub_filter '`/logout' '`$p/logout';
sub_filter '"/logout' '"$p/logout';
sub_filter '`/totp' '`$p/totp';
sub_filter '"/totp' '"$p/totp';
sub_filter '`/forgot-password' '`$p/forgot-password';
sub_filter '"/forgot-password' '"$p/forgot-password';
sub_filter '`/unauthorized' '`$p/unauthorized';
sub_filter '"/unauthorized' '"$p/unauthorized';
sub_filter '`/continue' '`$p/continue';
sub_filter '"/continue' '"$p/continue';
sub_filter '`/error' '`$p/error';
sub_filter '"/error' '"$p/error';
sub_filter '`/oidc/' '`$p/oidc/';
sub_filter '"/oidc/' '"$p/oidc/';
sub_filter '/assets/' '$p/assets/';
sub_filter '/favicon' '$p/favicon';
sub_filter '/site.webmanifest' '$p/site.webmanifest';
sub_filter '/apple-touch-icon' '$p/apple-touch-icon';
""".trimIndent()
        return "# Rewrites root-absolute paths in the Tinyauth UI/JS so it also works under the\n" +
            "# hidden Funnel sub-path. Substitution is applied only to Tinyauth responses.\n" + rules + "\n"
    }

    private fun generateIndexHtml(cfg: PrivateDashboardConfig): String {
        fun esc(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;")
            .replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")
        val cardsHtml = buildString {
            for (card in cfg.cards.filter { it.enabled }) {
                val href = "./" + card.subPath.trimStart('/') + "/"
                val iconClass = if (card.id == "files" || !card.stripPrefix) "" else " green"
                val icon = if (card.id == "files" || !card.stripPrefix) {
                    """<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M4 20h16a2 2 0 0 0 2-2V8a2 2 0 0 0-2-2h-7.93a2 2 0 0 1-1.66-.9l-.82-1.2A2 2 0 0 0 7.93 3H4a2 2 0 0 0-2 2v13c0 1.1.9 2 2 2Z"/></svg>"""
                } else {
                    """<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect width="20" height="8" x="2" y="2" rx="2" ry="2"/><rect width="20" height="8" x="2" y="14" rx="2" ry="2"/><line x1="6" x2="6.01" y1="6" y2="6"/><line x1="6" x2="6.01" y1="18" y2="18"/></svg>"""
                }
                append(
                    """
    <a class="card" href="${esc(href)}">
      <div class="card-top">
        <span class="icon$iconClass" aria-hidden="true">$icon</span>
        <span class="arrow" aria-hidden="true">&#8594;</span>
      </div>
      <div>
        <h2>${esc(card.name)}</h2>
        <p>${esc(card.description)}</p>
      </div>
      <span class="path">${esc(href)}</span>
    </a>
""".trimIndent(),
                )
                append("\n\n")
            }
        }
        val empty = if (cfg.cards.none { it.enabled }) {
            """    <p class="sub">No apps are enabled yet. Add a card from the Android app.</p>"""
        } else {
            ""
        }
        return """
<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<meta name="robots" content="noindex,nofollow">
<title>Private Dashboard</title>
<style>
  :root {
    color-scheme: dark;
    --bg: #080b10;
    --bg2: #0d131c;
    --line: rgba(148, 163, 184, .16);
    --text: #f1f5f9;
    --muted: #96a3b5;
    --accent: #60a5fa;
    --accent2: #34d399;
  }
  * { box-sizing: border-box; }
  html, body { min-height: 100%; }
  body {
    margin: 0;
    font: 15px/1.55 ui-sans-serif, system-ui, -apple-system, "Segoe UI", Roboto, sans-serif;
    color: var(--text);
    background:
      radial-gradient(900px 520px at 8% -10%, rgba(56, 189, 248, .16), transparent 60%),
      radial-gradient(760px 460px at 100% 0%, rgba(52, 211, 153, .10), transparent 58%),
      linear-gradient(180deg, var(--bg2), var(--bg) 58%);
    padding: calc(22px + env(safe-area-inset-top)) 18px calc(28px + env(safe-area-inset-bottom));
  }
  .wrap { width: min(920px, 100%); margin: 0 auto; }
  header { display: flex; align-items: flex-start; justify-content: space-between; gap: 16px; margin-bottom: 28px; }
  .eyebrow {
    margin: 0 0 6px; font-size: 11px; letter-spacing: .16em; text-transform: uppercase; color: var(--accent);
    font-weight: 700;
  }
  h1 { margin: 0; font-size: clamp(24px, 6vw, 34px); line-height: 1.1; letter-spacing: -.03em; }
  .sub { margin: 8px 0 0; color: var(--muted); font-size: 13px; max-width: 52ch; }
  .logout {
    flex: 0 0 auto; display: inline-flex; align-items: center; gap: 8px;
    border: 1px solid rgba(248, 113, 113, .28); color: #fecaca; background: rgba(127, 29, 29, .22);
    border-radius: 999px; padding: 9px 14px; font: inherit; font-weight: 600; cursor: pointer;
    -webkit-tap-highlight-color: transparent; transition: background .15s ease, border-color .15s ease;
  }
  .logout:hover { background: rgba(153, 27, 27, .38); border-color: rgba(248, 113, 113, .55); }
  .logout:disabled { opacity: .55; cursor: wait; }
  .grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(240px, 1fr)); gap: 14px; }
  .card {
    position: relative; display: flex; flex-direction: column; gap: 14px; min-height: 154px;
    padding: 18px; border-radius: 18px; border: 1px solid var(--line);
    background: linear-gradient(160deg, rgba(30, 41, 59, .72), rgba(15, 23, 42, .52));
    color: inherit; text-decoration: none; overflow: hidden;
    box-shadow: 0 18px 40px rgba(0, 0, 0, .22), inset 0 1px 0 rgba(255, 255, 255, .04);
    -webkit-tap-highlight-color: transparent;
    transition: transform .16s ease, border-color .16s ease, background .16s ease;
  }
  .card::after {
    content: ""; position: absolute; width: 120px; height: 120px; right: -45px; top: -45px;
    border-radius: 50%; background: radial-gradient(circle, rgba(96, 165, 250, .23), transparent 68%);
    pointer-events: none;
  }
  .card:hover { transform: translateY(-2px); border-color: rgba(96, 165, 250, .45); }
  .card:active { transform: translateY(0); }
  .card-top { display: flex; align-items: center; justify-content: space-between; gap: 10px; }
  .icon {
    width: 40px; height: 40px; display: grid; place-items: center; border-radius: 12px;
    background: rgba(96, 165, 250, .13); color: var(--accent); border: 1px solid rgba(96, 165, 250, .2);
  }
  .icon.green { background: rgba(52, 211, 153, .12); color: var(--accent2); border-color: rgba(52, 211, 153, .2); }
  .arrow { color: var(--muted); font-size: 18px; }
  .card h2 { margin: 0; font-size: 17px; letter-spacing: -.01em; }
  .card p { margin: 4px 0 0; color: var(--muted); font-size: 12.5px; }
  .path {
    margin-top: auto; align-self: flex-start; font: 11px/1 ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
    color: #cbd5e1; background: rgba(2, 6, 23, .55); border: 1px solid var(--line);
    padding: 6px 8px; border-radius: 7px;
  }
  footer { margin-top: 22px; color: #64748b; font-size: 11.5px; display: flex; gap: 8px; align-items: center; }
  .dot { width: 6px; height: 6px; border-radius: 50%; background: var(--accent2); box-shadow: 0 0 10px rgba(52, 211, 153, .8); }
  @media (max-width: 540px) {
    header { flex-direction: column; }
    .logout { width: 100%; justify-content: center; }
    .grid { grid-template-columns: 1fr; }
  }
</style>
</head>
<body>
<div class="wrap">
  <header>
    <div>
      <p class="eyebrow">One-Gate Private Access</p>
      <h1>Private Dashboard</h1>
      <p class="sub">Authenticated workspace for internal services behind the hidden Funnel gate.</p>
    </div>
    <button class="logout" id="logout" type="button" aria-label="Log out">
      <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h4"/><polyline points="16 17 21 12 16 7"/><line x1="21" x2="9" y1="12" y2="12"/></svg>
      Logout
    </button>
  </header>

  <main class="grid">
$empty$cardsHtml  </main>

  <footer><span class="dot"></span> Session protected by Tinyauth · NGINX auth_request</footer>
</div>
<script>
  const btn = document.getElementById('logout');
  btn.addEventListener('click', async () => {
    btn.disabled = true;
    try {
      await fetch('./api/user/logout', { method: 'POST', credentials: 'same-origin' });
    } catch (_) {}
    window.location.replace('./');
  });
</script>
</body>
</html>
""".trimIndent() + "\n"
    }

    private fun nginxQuote(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun pcreEscape(value: String): String = buildString {
        for (ch in value) {
            if (ch in charArrayOf('\\', '.', '^', '$', '|', '?', '*', '+', '(', ')', '[', ']', '{', '}')) append('\\')
            append(ch)
        }
    }

    /**
     * Makes a proxied app work below the hidden gate prefix (`/<secret><subPath>/`).
     *
     * Apps configured with their own sub-path (for example FileBrowser's baseURL `/files/`)
     * emit absolute URLs rooted at that sub-path. Apps mounted at `/` emit URLs rooted at the
     * origin. Both need the gate prefix prepended in HTML, CSS, JS and redirects; doing this
     * per card in NGINX keeps the fix generic for every card added later.
     */
    private fun appendCardProxyRewrites(
        out: StringBuilder,
        card: PrivateDashboardCard,
        path: String,
        prefix: String,
    ) {
        val mount = prefix + path
        val mountRe = pcreEscape(mount)
        // Root-relative redirect target: root apps get the full mount prepended, while
        // base-URL apps already include their sub-path, so only the gate prefix is added.
        val redirectBase = if (card.stripPrefix) mount else prefix
        val redirectTo = nginxQuote(redirectBase + "/${'$'}1")

        out.appendLine("        proxy_set_header Accept-Encoding \"\";")
        out.appendLine("        gunzip on;")
        out.appendLine("        proxy_set_header X-Forwarded-Prefix ${nginxQuote(mount)};")
        out.appendLine("        # Keep every app URL, asset and redirect inside the hidden gate prefix.")
        out.appendLine("        proxy_redirect ~^/(?!${mountRe}/)(.*)${'$'} $redirectTo;")
        out.appendLine("        proxy_redirect ~^https?://[^/]+/(?!${mountRe}/)(.*)${'$'} $redirectTo;")
        out.appendLine("        proxy_redirect ~^https?://[^/]+(${mountRe}/.*)${'$'} ${'$'}1;")
        out.appendLine("        sub_filter_once off;")
        if (card.stripPrefix) {
            out.appendLine(
                "        sub_filter_types text/css text/javascript application/javascript " +
                    "application/manifest+json image/svg+xml;",
            )
        } else {
            // Base-URL apps (FileBrowser) generate their JS URLs from the HTML config,
            // so rewrite HTML/CSS but leave JS/JSON payloads untouched.
            out.appendLine(
                "        sub_filter_types text/css application/manifest+json image/svg+xml;",
            )
        }

        val pairs = LinkedHashMap<String, String>()
        if (!card.stripPrefix) {
            // The app is configured with Base URL = card sub-path (FileBrowser: /files/).
            for (quote in listOf("\"", "'", "`", "(", "=")) {
                pairs["$quote$path/"] = "$quote$mount/"
            }
            for (quote in listOf("\"", "'", "`")) {
                pairs["$quote$path$quote"] = "$quote$mount$quote"
            }
        } else {
            // The app expects to live at /. Rewrite common root-relative asset/API roots.
            val roots = listOf(
                "api/", "public/", "assets/", "static/", "build/", "dist/", "js/", "css/",
                "img/", "images/", "fonts/", "media/", "uploads/", "content/", "resources/",
                "files/", "download/", "thumbnail", "auth/", "oauth/", "login", "logout",
                "register", "signin", "signup", "socket.io", "ws/", "graphql", "favicon",
                "manifest", "robots.txt", "service-worker", "workbox-",
            )
            for (root in roots) {
                for (quote in listOf("\"", "'", "`")) {
                    pairs["$quote/$root"] = "$quote$mount/$root"
                }
                pairs["url(/$root"] = "url($mount/$root)"
                val bare = root.trimEnd('/')
                if (bare != root) {
                    for (quote in listOf("\"", "'", "`")) {
                        pairs["$quote/$bare$quote"] = "$quote$mount/$bare$quote"
                    }
                }
            }
            for (attr in listOf("href", "src", "action", "poster")) {
                pairs["$attr=\"/\""] = "$attr=\"$mount/\""
                pairs["$attr='/'" ] = "$attr='$mount/'"
            }
        }
        for ((from, to) in pairs) {
            out.appendLine("        sub_filter ${nginxQuote(from)} ${nginxQuote(to)};")
        }
    }

    private fun generateNginx(cfg: PrivateDashboardConfig, publicHost: String): String {
        val prefix = cfg.secretPath
        val apps = buildString {
            for (card in cfg.cards) {
                val path = card.subPath
                if (!card.enabled) {
                    appendLine("    location = $path { return 404; }")
                    appendLine("    location ^~ $path/ { return 404; }")
                    continue
                }
                val proxyTarget = "http://127.0.0.1:${card.port}" + if (card.stripPrefix) "/" else ""
                appendLine("    location = $path {")
                appendLine("        include snippets/tinyauth-protect.conf;")
                appendLine("        return 308 ${'$'}avps_prefix$path/;")
                appendLine("    }")
                appendLine("    location ^~ $path/ {")
                appendLine("        include snippets/tinyauth-protect.conf;")
                appendLine("        proxy_pass $proxyTarget;")
                appendLine("        proxy_http_version 1.1;")
                appendLine("        proxy_set_header Host ${'$'}http_host;")
                appendLine("        proxy_set_header X-Real-IP ${'$'}remote_addr;")
                appendLine("        proxy_set_header X-Forwarded-For ${'$'}remote_addr;")
                appendLine("        proxy_set_header X-Forwarded-Proto ${'$'}avps_proto;")
                appendLine("        proxy_set_header X-Forwarded-Host ${'$'}http_host;")
                appendLine("        proxy_set_header Upgrade ${'$'}http_upgrade;")
                appendLine("        proxy_set_header Connection ${'$'}connection_upgrade;")
                appendLine("        proxy_set_header Remote-User ${'$'}ty_user;")
                appendLine("        proxy_connect_timeout 60s;")
                appendLine("        proxy_send_timeout 3600s;")
                appendLine("        proxy_read_timeout 3600s;")
                appendLine("        proxy_request_buffering off;")
                appendCardProxyRewrites(this, card, path, prefix)
                appendLine("    }")
            }
        }
        val nginxBind = if (settings.serviceLanAccess("nginx")) "0.0.0.0" else "127.0.0.1"
        val tpl = """
# Generated by AndroidVPS — One-Gate Private Dashboard (managed from the app).
# NGINX listens on $nginxBind and is reached through FunnelProxy (127.0.0.1:8888).
map §http_upgrade §connection_upgrade {
    default upgrade;
    ''      close;
}
map §http_x_forwarded_proto §avps_proto {
    default http;
    https   https;
}

server {
    server_tokens off;
    listen $nginxBind:$NGINX_PORT default_server;
    server_name _;
    root /var/www/private-dashboard;
    index index.html;
    client_max_body_size 512m;
    client_body_timeout 3600s;
    send_timeout 3600s;
    absolute_redirect off;

    set §avps_prefix "$prefix";

    add_header X-Content-Type-Options "nosniff" always;
    add_header X-Frame-Options "DENY" always;
    add_header Referrer-Policy "no-referrer" always;

    # Internal auth_request subrequest to Tinyauth. Client supplied headers are ignored and
    # rebuilt from server-side variables only.
    location = /__tinyauth {
        internal;
        proxy_pass http://127.0.0.1:$TINYAUTH_PORT/api/auth/nginx;
        proxy_pass_request_body off;
        proxy_set_header Content-Length "";
        proxy_set_header Content-Type "";
        proxy_set_header X-Original-URL "§avps_proto://$publicHost§avps_prefix§request_uri";
        proxy_set_header X-Original-Method §request_method;
        proxy_set_header X-Real-IP §remote_addr;
        proxy_set_header X-Forwarded-For §remote_addr;
        proxy_set_header X-Forwarded-Proto §avps_proto;
        # Tinyauth rejects requests carrying both auth_request and forward-auth headers.
        # Clear anything a client may have sent so only X-Original-URL identifies this call.
        proxy_set_header X-Forwarded-Host "";
        proxy_set_header X-Forwarded-Uri "";
        proxy_set_header X-Forwarded-Prefix "";
    }

    # Redirect to the Tinyauth login URL, adding the hidden sub-path back in front.
    location @ty_denied {
        if (§ty_url ~ "^(https?://[^/]+)(/.*)§") {
            return 302 §1§avps_prefix§2;
        }
        return 302 §avps_prefix/login;
    }

    # ---- Protected dashboard -------------------------------------------------------
    location = / {
        include snippets/tinyauth-protect.conf;
        try_files /index.html =404;
        add_header Cache-Control "no-store" always;
    }
    location / {
        include snippets/tinyauth-protect.conf;
        try_files §uri §uri/ /index.html;
    }

    # ---- Protected apps ------------------------------------------------------------
$apps
    # ---- Tinyauth internal UI/API (no auth_request on these) ----------------------
    location ^~ /api/auth/ {
        return 404;
    }
    location ^~ /api/ {
        proxy_pass http://127.0.0.1:$TINYAUTH_PORT;
        proxy_http_version 1.1;
        proxy_set_header Host $publicHost;
        proxy_set_header X-Real-IP §remote_addr;
        proxy_set_header X-Forwarded-For §remote_addr;
        proxy_set_header X-Forwarded-Proto §avps_proto;
        proxy_set_header X-Forwarded-Host $publicHost;
    }
    location ~ ^/(login|logout|totp|forgot-password|unauthorized|error|continue|authorize|oidc/authorize)/?§ {
        proxy_pass http://127.0.0.1:$TINYAUTH_PORT;
        proxy_http_version 1.1;
        proxy_set_header Accept-Encoding "";
        proxy_set_header Host $publicHost;
        proxy_set_header X-Real-IP §remote_addr;
        proxy_set_header X-Forwarded-For §remote_addr;
        proxy_set_header X-Forwarded-Proto §avps_proto;
        proxy_set_header X-Forwarded-Host $publicHost;
        proxy_hide_header Cache-Control;
        add_header Cache-Control "no-store" always;
        add_header X-Content-Type-Options "nosniff" always;
        add_header X-Frame-Options "DENY" always;
        add_header Referrer-Policy "no-referrer" always;
        include snippets/tinyauth-rewrite.conf;
    }
    location ^~ /assets/ {
        proxy_pass http://127.0.0.1:$TINYAUTH_PORT;
        proxy_http_version 1.1;
        proxy_set_header Accept-Encoding "";
        proxy_set_header Host $publicHost;
        proxy_set_header X-Forwarded-Proto §avps_proto;
        proxy_hide_header Cache-Control;
        add_header Cache-Control "no-store" always;
        add_header X-Content-Type-Options "nosniff" always;
        add_header X-Frame-Options "DENY" always;
        add_header Referrer-Policy "no-referrer" always;
        include snippets/tinyauth-rewrite.conf;
    }
    location ~ ^/(favicon[^/]*|apple-touch-icon\.png|site\.webmanifest|robots\.txt)§ {
        proxy_pass http://127.0.0.1:$TINYAUTH_PORT;
        proxy_http_version 1.1;
        proxy_set_header Accept-Encoding "";
        proxy_set_header Host $publicHost;
        include snippets/tinyauth-rewrite.conf;
    }
    location ^~ /resources/ {
        proxy_pass http://127.0.0.1:$TINYAUTH_PORT;
        proxy_http_version 1.1;
        proxy_set_header Host $publicHost;
    }
    location ^~ /.well-known/ {
        proxy_pass http://127.0.0.1:$TINYAUTH_PORT;
        proxy_http_version 1.1;
        proxy_set_header Host $publicHost;
    }
}
""".trimIndent()
        return tpl.replace("§", "$") + "\n"
    }
}
