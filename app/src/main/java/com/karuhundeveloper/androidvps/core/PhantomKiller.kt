package com.karuhundeveloper.androidvps.core

/**
 * Android 12+ "phantom process killer": the activity manager kills background child
 * processes of an app once they pile up (~32). A chroot full of daemons trips it, so the
 * monitor can be switched off with a global setting through root.
 */
object PhantomKiller {

    private const val KEY = "settings_enable_monitor_phantom_procs"

    data class Status(
        val value: String?,          // "false" = monitor off, "true"/null = on
        val maxPhantom: String? = null,
    ) {
        val monitorOn: Boolean get() = value != "false"
    }

    fun status(): Status {
        val result = Root.exec(
            "settings get global $KEY; " +
                "device_config get activity_manager max_phantom_processes 2>/dev/null",
        )
        val lines = result.lines.map { it.trim() }.filter { it.isNotEmpty() && it != "null" }
        val value = lines.firstOrNull()
        return Status(value = value?.takeIf { it == "true" || it == "false" }, maxPhantom = lines.getOrNull(1))
    }

    /** Monitor off: the kernel/activity manager stops killing chroot children. */
    fun disable(): Boolean =
        Root.exec("settings put global $KEY false").ok

    /** Puts the stock behaviour back. */
    fun enable(): Boolean =
        Root.exec("settings put global $KEY true").ok
}
