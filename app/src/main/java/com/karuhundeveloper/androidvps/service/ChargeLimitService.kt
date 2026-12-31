package com.karuhundeveloper.androidvps.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.karuhundeveloper.androidvps.AndroidVpsApp
import com.karuhundeveloper.androidvps.core.ChargeControl
import com.karuhundeveloper.androidvps.core.ChargeLimiter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Lightweight background monitor for the charge limiter; no foreground notification. */
class ChargeLimitService : Service() {

    companion object {
        fun start(ctx: Context) = runCatching {
            ctx.startService(Intent(ctx, ChargeLimitService::class.java))
        }

        fun stop(ctx: Context) = runCatching {
            ctx.stopService(Intent(ctx, ChargeLimitService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var limiter: ChargeLimiter

    override fun onCreate() {
        super.onCreate()
        val app = application as AndroidVpsApp
        limiter = ChargeLimiter(this, ChargeControl(this), app.controller.settings)
        scope.launch {
            while (isActive) {
                limiter.tick()
                delay(15_000)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
