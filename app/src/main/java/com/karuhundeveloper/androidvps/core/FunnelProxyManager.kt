package com.karuhundeveloper.androidvps.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** One user-defined route behind the private Funnel door (public 8443 → local proxy 8888). */
data class FunnelRoute(
    val id: String,
    val path: String,
    val label: String,
    val port: Int,
    val enabled: Boolean = true,
)

/** A locally listening process offered by the Add Sub-Route auto-detect list. */
data class DetectedPort(
    val port: Int,
    val name: String,
    val cmd: String,
)

/**
 * Stores Funnel sub-routes and generates the dedicated internal reverse proxy that sits
 * between Tailscale Funnel port 8443 and the apps on localhost.
 *
 * The proxy listens on 127.0.0.1:8888 with its own config/pid (separate from the user's
 * nginx/Caddy web server on 8088), so regenerating routes can never disturb the web server.
 */
class FunnelProxyManager(
    private val ctx: Context,
    private val paths: Paths,
    private val chroot: Chroot,
) {
    companion object {
        const val PROXY_PORT = 8888
        const val SERVICE_ID = "funnelproxy"
        const val CONF_DIR = "/etc/avps/funnel-proxy"
        const val NGINX_CONF = "$CONF_DIR/nginx.conf"
        const val CADDYFILE = "$CONF_DIR/Caddyfile"
        const val PID_FILE = "/run/funnelproxy.pid"

        private const val PREFS = "avps_funnel"
        private const val KEY_ROUTES = "routes_v1"
        private const val KEY_MAIN_PORT = "main_port"
        const val DEFAULT_MAIN_PORT = 8080
    }

    private val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val root get() = paths.rootfsPath.trimEnd('/')
    private fun host(inner: String) = root + inner

    fun mainPort(): Int = prefs.getInt(KEY_MAIN_PORT, DEFAULT_MAIN_PORT)
        .takeIf { it in 1..65535 && it != PROXY_PORT } ?: DEFAULT_MAIN_PORT

    fun saveMainPort(port: Int): Boolean {
        if (port !in 1..65535 || port == PROXY_PORT) return false
        prefs.edit().putInt(KEY_MAIN_PORT, port).apply()
        return true
    }

    fun routes(): List<FunnelRoute> {
        val raw = prefs.getString(KEY_ROUTES, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { continue }
                    val path = normalizePath(o.optString("path")) ?: continue
                    val port = o.optInt("port", 0)
                    if (port !in 1..65535) continue
                    add(
                        FunnelRoute(
                            id = id,
                            path = path,
                            label = o.optString("label").trim(),
                            port = port,
                            enabled = o.optBoolean("enabled", true),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun persist(list: List<FunnelRoute>) {
        val arr = JSONArray()
        for (r in list) {
            arr.put(
                JSONObject()
                    .put("id", r.id)
                    .put("path", r.path)
                    .put("label", r.label)
                    .put("port", r.port)
                    .put("enabled", r.enabled),
            )
        }
        prefs.edit().putString(KEY_ROUTES, arr.toString()).apply()
    }

    /** Normalizes a user path to `/segment[/segment...]`; returns null for `/` or invalid input. */
    fun normalizePath(raw: String): String? {
        var p = raw.trim()
        if (p.isEmpty()) return null
        if (!p.startsWith("/")) p = "/$p"
        while (p.length > 1 && p.endsWith("/")) p = p.dropLast(1)
        if (p == "/") return null
        if (!Regex("^/[A-Za-z0-9._~-]+(/[A-Za-z0-9._~-]+)*$").matches(p)) return null
        return p
    }

    fun validatePort(port: Int): String? = when {
        port !in 1..65535 -> "Port must be between 1 and 65535"
        port == PROXY_PORT -> "Port $PROXY_PORT is reserved for the internal reverse proxy"
        port == 443 || port == 8443 -> "Port $port is the public Funnel port, not a local target"
        else -> null
    }

    fun newRouteId(): String = UUID.randomUUID().toString().take(8)

    /** Generates the proxy config, validates it, and only then replaces the active config file. */
    fun prepare(useCaddy: Boolean, candidate: List<FunnelRoute>): Result<Unit> = runCatching {
        val content = generateConfig(useCaddy, candidate)
        Root.mkdirs(host(CONF_DIR))
        Root.mkdirs(host("/var/log/avps"))
        val target = if (useCaddy) CADDYFILE else NGINX_CONF
        val tmp = "$target.new"
        if (!Root.writeText(host(tmp), content, "644")) {
            error("Could not write reverse proxy config into the chroot")
        }
        val testCmd = if (useCaddy) {
            "/usr/local/bin/caddy validate --config $tmp --adapter caddyfile 2>&1"
        } else {
            "/usr/sbin/nginx -t -c $tmp 2>&1"
        }
        val (code, out) = chroot.execCapture(testCmd, 15_000)
        if (code != 0) {
            Root.exec("rm -f ${Root.q(host(tmp))}")
            val tail = out.lines().map { it.trim() }.filter { it.isNotEmpty() }.takeLast(5).joinToString(" · ")
            error("Reverse proxy rejected the config" + (if (tail.isNotBlank()) ": ${tail.take(400)}" else " (exit $code)"))
        }
        val mv = Root.exec("mv -f ${Root.q(host(tmp))} ${Root.q(host(target))}; chmod 644 ${Root.q(host(target))}")
        if (!mv.ok) error("Could not install reverse proxy config: ${mv.text.take(240)}")
    }

    fun commitRoutes(candidate: List<FunnelRoute>) = persist(candidate)

    /** Writes the config without running `nginx -t` (used for startup/first defs). */
    fun syncConfig(useCaddy: Boolean, list: List<FunnelRoute> = routes()): Boolean {
        val content = generateConfig(useCaddy, list)
        Root.mkdirs(host(CONF_DIR))
        Root.mkdirs(host("/var/log/avps"))
        val target = if (useCaddy) CADDYFILE else NGINX_CONF
        return Root.writeText(host(target), content, "644")
    }

    /** True when a master process is alive and accepted a reload signal. */
    fun reload(useCaddy: Boolean): Boolean {
        val pid = Root.readText(host(PID_FILE))?.trim()?.toIntOrNull() ?: return false
        if (pid <= 1 || !Root.exists("/proc/$pid")) return false
        return if (useCaddy) {
            chroot.execCapture(
                "/usr/local/bin/caddy reload --config $CADDYFILE --adapter caddyfile 2>&1",
                10_000,
            ).first == 0
        } else {
            Root.exec("kill -HUP $pid").ok
        }
    }

    fun proxyCommand(useCaddy: Boolean): String = if (useCaddy) {
        "/usr/local/bin/caddy run --config $CADDYFILE --adapter caddyfile"
    } else {
        "/usr/sbin/nginx -c $NGINX_CONF -g 'daemon off;'"
    }

    private fun nginxConfig(list: List<FunnelRoute>): String = buildString {
        appendLine("# Generated by AndroidVPS Funnel Proxy — regenerated from saved routes.")
        appendLine("worker_processes 1;")
        appendLine("pid $PID_FILE;")
        appendLine("error_log /var/log/avps/funnelproxy-error.log warn;")
        appendLine("events { worker_connections 512; }")
        appendLine("http {")
        appendLine("    default_type text/plain;")
        appendLine("    access_log off;")
        appendLine("    client_max_body_size 512m;")
        appendLine("    gzip on;")
        appendLine("    gzip_vary on;")
        appendLine("    gzip_proxied any;")
        appendLine("    gzip_min_length 1024;")
        appendLine("    gzip_comp_level 5;")
        appendLine("    gzip_types text/css text/javascript application/javascript application/json application/manifest+json image/svg+xml text/plain text/xml application/xml;")
        appendLine("    map \$http_upgrade \$connection_upgrade { default upgrade; '' close; }")
        appendLine("    server {")
        appendLine("        listen 127.0.0.1:$PROXY_PORT;")
        appendLine("        server_name _;")
        appendLine("        location = / { return 404 \"Not Found\\n\"; }")
        for (r in list.filter { it.enabled }) {
            val prefix = r.path
            val headers = buildString {
                appendLine("            proxy_pass http://127.0.0.1:${r.port}/;")
                appendLine("            proxy_http_version 1.1;")
                appendLine("            proxy_set_header Host \$host;")
                appendLine("            proxy_set_header X-Real-IP \$remote_addr;")
                appendLine("            proxy_set_header X-Forwarded-For \$proxy_add_x_forwarded_for;")
                appendLine("            proxy_set_header X-Forwarded-Proto https;")
                appendLine("            proxy_set_header X-Forwarded-Prefix $prefix;")
                appendLine("            proxy_set_header Accept-Encoding \"\";")
                appendLine("            proxy_set_header Upgrade \$http_upgrade;")
                appendLine("            proxy_set_header Connection \$connection_upgrade;")
                appendLine("            proxy_read_timeout 3600s;")
                appendLine("            proxy_buffering off;")
            }
            appendLine("        location = $prefix {")
            append(headers)
            appendLine("        }")
            appendLine("        location ^~ $prefix/ {")
            append(headers)
            appendLine("        }")
        }
        appendLine("        location / { return 404 \"Not Found\\n\"; }")
        appendLine("    }")
        appendLine("}")
    }

    private fun caddyConfig(list: List<FunnelRoute>): String = buildString {
        appendLine("# Generated by AndroidVPS Funnel Proxy — regenerated from saved routes.")
        appendLine(":8888 {")
        appendLine("    bind 127.0.0.1")
        appendLine("    route {")
        appendLine("        @root path /")
        appendLine("        respond @root \"Not Found\" 404")
        for (r in list.filter { it.enabled }) {
            appendLine("        redir ${r.path} ${r.path}/ 308")
            appendLine("        handle_path ${r.path}/* {")
            appendLine("            header_up Accept-Encoding \"\"")
            appendLine("            reverse_proxy 127.0.0.1:${r.port}")
            appendLine("        }")
        }
        appendLine("        respond \"Not Found\" 404")
        appendLine("    }")
        appendLine("}")
    }

    private fun generateConfig(useCaddy: Boolean, list: List<FunnelRoute>): String =
        if (useCaddy) caddyConfig(list) else nginxConfig(list)
}
