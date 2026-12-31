package com.karuhundeveloper.androidvps.core

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Small persisted settings that are not secrets. Tokens and passwords live in
 * EncryptedSharedPreferences instead.
 */
class Settings(ctx: Context) {

    private val prefs = ctx.getSharedPreferences("avps_settings", Context.MODE_PRIVATE)
    private val _changes = MutableStateFlow(0L)
    val changes = _changes.asStateFlow()
    private fun changed() { _changes.value = _changes.value + 1 }

    var webServer: String
        get() = prefs.getString("web_server", "nginx") ?: "nginx"
        set(value) = prefs.edit().putString("web_server", value).also { changed() }.apply()

    var sshEnabled: Boolean
        get() = prefs.getBoolean("ssh_enabled", false)
        set(value) = prefs.edit().putBoolean("ssh_enabled", value).also { changed() }.apply()

    var sshPort: Int
        get() = prefs.getInt("ssh_port", 2222)
        set(value) = prefs.edit().putInt("ssh_port", value).also { changed() }.apply()

    var sshPasswordAuth: Boolean
        get() = prefs.getBoolean("ssh_password_auth", false)
        set(value) = prefs.edit().putBoolean("ssh_password_auth", value).also { changed() }.apply()

    var mariadbEnabled: Boolean
        get() = prefs.getBoolean("mariadb_enabled", false)
        set(value) = prefs.edit().putBoolean("mariadb_enabled", value).also { changed() }.apply()

    var postgresEnabled: Boolean
        get() = prefs.getBoolean("postgres_enabled", false)
        set(value) = prefs.edit().putBoolean("postgres_enabled", value).also { changed() }.apply()

    var tunnelProtocol: String
        get() = prefs.getString("tunnel_protocol", "auto") ?: "auto"
        set(value) = prefs.edit().putString("tunnel_protocol", value).also { changed() }.apply()

    var tunnelMode: String
        get() = prefs.getString("tunnel_mode", "token") ?: "token"
        set(value) = prefs.edit().putString("tunnel_mode", value).also { changed() }.apply()

    var terminalFontSize: Int
        get() = prefs.getInt("terminal_font_size", 13).coerceIn(9, 22)
        set(value) = prefs.edit().putInt("terminal_font_size", value.coerceIn(9, 22)).also { changed() }.apply()

    var mcpEnabled: Boolean
        get() = prefs.getBoolean("mcp_enabled", false)
        set(value) = prefs.edit().putBoolean("mcp_enabled", value).also { changed() }.apply()

    var mcpPort: Int
        get() = prefs.getInt("mcp_port", 8790).coerceIn(1024, 65535)
        set(value) = prefs.edit().putInt("mcp_port", value.coerceIn(1024, 65535)).also { changed() }.apply()

    var mcpAllowLan: Boolean
        get() = prefs.getBoolean("mcp_allow_lan", false)
        set(value) = prefs.edit().putBoolean("mcp_allow_lan", value).also { changed() }.apply()

    var mcpAllowShell: Boolean
        get() = prefs.getBoolean("mcp_allow_shell", false)
        set(value) = prefs.edit().putBoolean("mcp_allow_shell", value).also { changed() }.apply()

    /** Default bind mode for services seen for the first time. Existing services keep their own toggle. */
    var lanAccessDefault: Boolean
        get() = prefs.getBoolean("lan_access_default", false)
        set(value) = prefs.edit().putBoolean("lan_access_default", value).also { changed() }.apply()

    // ---- appearance ------------------------------------------------------------------
    var themeMode: String
        get() = prefs.getString("theme_mode", "auto") ?: "auto"
        set(value) = prefs.edit().putString("theme_mode", value).also { changed() }.apply()

    // ---- home shortcuts --------------------------------------------------------------
    var homeShortcuts: String
        get() = prefs.getString("home_shortcuts", "tailscale,tunnel") ?: "tailscale,tunnel"
        set(value) = prefs.edit().putString("home_shortcuts", value).also { changed() }.apply()

    // ---- charge limiter --------------------------------------------------------------
    var chargeLimitEnabled: Boolean
        get() = prefs.getBoolean("charge_limit_enabled", false)
        set(value) = prefs.edit().putBoolean("charge_limit_enabled", value).also { changed() }.apply()

    var chargeStopAt: Int
        get() = prefs.getInt("charge_stop_at", 80).coerceIn(40, 100)
        set(value) = prefs.edit().putInt("charge_stop_at", value.coerceIn(40, 100)).also { changed() }.apply()

    var chargeResumeAt: Int
        get() = prefs.getInt("charge_resume_at", 75).coerceIn(30, 99)
        set(value) = prefs.edit().putInt("charge_resume_at", value.coerceIn(30, 99)).also { changed() }.apply()

    var chargeBypass: Boolean
        get() = prefs.getBoolean("charge_bypass", false)
        set(value) = prefs.edit().putBoolean("charge_bypass", value).also { changed() }.apply()

    // ---- per-service supervision options ---------------------------------------------
    fun serviceWatchdog(id: String): Boolean = prefs.getBoolean("svc.$id.watchdog", false)
    fun setServiceWatchdog(id: String, on: Boolean) =
        prefs.edit().putBoolean("svc.$id.watchdog", on).also { changed() }.apply()

    fun serviceHealth(id: String): Boolean = prefs.getBoolean("svc.$id.health", false)
    fun setServiceHealth(id: String, on: Boolean) =
        prefs.edit().putBoolean("svc.$id.health", on).also { changed() }.apply()

    // ---- per-service network binding ------------------------------------------------
    fun hasServiceLanAccess(id: String): Boolean = prefs.contains("svc.$id.lan_access")

    fun serviceLanAccess(id: String): Boolean = prefs.getBoolean("svc.$id.lan_access", false)

    /**
     * Persists the current default only when the service is first seen, so flipping the
     * global default later affects new services without silently changing existing ones.
     */
    fun ensureServiceLanAccess(id: String): Boolean {
        if (!prefs.contains("svc.$id.lan_access")) {
            prefs.edit().putBoolean("svc.$id.lan_access", lanAccessDefault).apply()
        }
        return serviceLanAccess(id)
    }

    fun setServiceLanAccess(id: String, on: Boolean) =
        prefs.edit().putBoolean("svc.$id.lan_access", on).also { changed() }.apply()

    // ---- papermc ---------------------------------------------------------------------
    var paperVersion: String
        get() = prefs.getString("paper_version", "") ?: ""
        set(value) = prefs.edit().putString("paper_version", value).also { changed() }.apply()

    fun getInt(key: String, default: Int): Int = prefs.getInt(key, default)
    fun putInt(key: String, value: Int) = prefs.edit().putInt(key, value).also { changed() }.apply()
    fun getString(key: String, default: String): String = prefs.getString(key, default) ?: default
    fun putString(key: String, value: String) = prefs.edit().putString(key, value).also { changed() }.apply()
}
