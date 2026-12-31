package com.karuhundeveloper.androidvps.core

import android.content.Context

/**
 * Hysteresis controller for the charge limiter.
 *
 * At [Settings.chargeStopAt] charging is cut through the kernel sysfs switch; it only comes
 * back at [Settings.chargeResumeAt]. A hard failsafe re-enables charging below 20% so the
 * phone can never be stranded. Writes only happen when the desired state changes.
 */
class ChargeLimiter(private val ctx: Context, private val control: ChargeControl, private val settings: Settings) {

    @Volatile
    private var paused = false

    data class Status(
        val supported: Boolean,
        val enabled: Boolean,
        val paused: Boolean,
        val level: Int,
        val temperature: Float?,
        val charging: Boolean,
        val switchPath: String?,
    )

    fun status(): Status {
        val sw = control.detect()
        val level = control.level()
        val charging = control.charging()
        return Status(
            supported = sw != null,
            enabled = settings.chargeLimitEnabled,
            paused = settings.chargeLimitEnabled && (!charging || paused),
            level = level,
            temperature = control.temperature(),
            charging = charging,
            switchPath = sw?.path,
        )
    }

    /** Called periodically by [com.karuhundeveloper.androidvps.service.ChargeLimitService]. */
    fun tick() {
        if (!settings.chargeLimitEnabled) return
        val sw = control.detect() ?: return
        val level = control.level()
        val shouldPause = settings.chargeBypass || level >= settings.chargeStopAt
        val shouldResume = !settings.chargeBypass && level <= settings.chargeResumeAt || level <= 20
        if (shouldResume && paused) {
            if (control.setCharging(true)) paused = false
        } else if (shouldPause && !paused) {
            if (control.setCharging(false)) paused = true
        } else if (!paused && shouldPause) {
            paused = control.setCharging(false)
        }
    }

    /** Restores normal charging when the feature is switched off. */
    fun restore() {
        if (paused) control.setCharging(true)
        paused = false
    }
}
