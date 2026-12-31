package com.karuhundeveloper.androidvps.core

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

/**
 * Battery charge limiter.
 *
 * Android exposes no public API to stop charging. On a rooted phone the kernel usually has a
 * sysfs switch; the exact node differs per vendor. [detect] probes the common ones once and
 * caches the first that exists, [setCharging] flips it.
 */
class ChargeControl(private val ctx: Context) {

    data class Switch(val path: String, val offValue: String, val onValue: String)

    @Volatile
    private var cached: Switch? = null

    fun level(): Int = battery().getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)

    fun temperature(): Float? {
        val intent: Intent = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val tenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        return if (tenths == Int.MIN_VALUE) null else tenths / 10f
    }

    fun charging(): Boolean = battery().isCharging

    private fun battery(): BatteryManager =
        ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager

    fun detect(): Switch? {
        cached?.let { return it }
        val found = CANDIDATES.firstOrNull { Root.exec("[ -w ${Root.q(it.path)} ] && echo yes").lines.firstOrNull() == "yes" }
        if (found != null) cached = found
        return found
    }

    fun setCharging(on: Boolean): Boolean {
        val sw = detect() ?: return false
        val ok = Root.writeText(sw.path, if (on) sw.onValue else sw.offValue)
        if (!ok) {
            // A disappeared node (kernel change, sysfs remounted) must be probed again.
            cached = null
        }
        return ok
    }

    /** Current raw switch value, for status text. */
    fun switchValue(): String? = cached?.let { Root.readText(it.path)?.trim() }

    companion object {
        private const val BASE = "/sys/class/power_supply/battery"
        private val CANDIDATES = listOf(
            ChargeControl.Switch("$BASE/charging_enabled", "0", "1"),
            ChargeControl.Switch("$BASE/battery_charging_enabled", "0", "1"),
            ChargeControl.Switch("$BASE/input_suspend", "1", "0"),
            ChargeControl.Switch("$BASE/charge_disable", "1", "0"),
            ChargeControl.Switch("$BASE/charging", "0", "1"),
            ChargeControl.Switch("/sys/class/power_supply/battery/charge_control_limit", "0", "1"),
        )
    }
}
