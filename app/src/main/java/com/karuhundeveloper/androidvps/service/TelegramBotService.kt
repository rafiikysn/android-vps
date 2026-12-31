package com.karuhundeveloper.androidvps.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.karuhundeveloper.androidvps.core.BotEngine
import com.karuhundeveloper.androidvps.core.SharingManager
import com.karuhundeveloper.androidvps.core.Settings
import com.karuhundeveloper.androidvps.core.Paths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps the Telegram bot alive while the app is in the background. The bot talks to the
 * Debian chroot through su, so this is the only piece that has to live on the Android side.
 */
class TelegramBotService : Service() {

    companion object {
        private const val CHANNEL = "avps_bot"
        private const val NOTIF_ID = 4212
        val running = MutableStateFlow(false)
        val status = MutableStateFlow<String?>(null)

        fun start(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, TelegramBotService::class.java))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, TelegramBotService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stop = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private var lastActivityLine = 0

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Telegram bot", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("AndroidVPS Bot")
            .setContentText("Listening for Telegram commands")
            .setOngoing(true)
            .build()
        startForeground(NOTIF_ID, notification)
    }

    private fun secretPrefs(): SharedPreferences {
        val key = MasterKey.Builder(this).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        return EncryptedSharedPreferences.create(
            this, "avps_secrets", key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!started.compareAndSet(false, true)) return START_STICKY
        val paths = Paths(this)
        val settings = Settings(this)
        val secrets = secretPrefs()
        val engine = BotEngine(this, paths, settings, secrets)

        scope.launch {
            if (engine.token.isBlank() || engine.adminChatId.isBlank()) {
                status.value = "Bot token or admin chat ID is missing"
                running.value = false
                stopSelf()
                return@launch
            }
            if (engine.notifyLifecycle) {
                runCatching {
                    engine.sendLong(engine.adminChatId.toLong(), "Bot started · mode: ${engine.mode} · model: ${engine.model}")
                }
            }
            running.value = true
            val poller = launch {
                engine.pollLoop(stopped = { stop.get() }) { alive, err ->
                    if (alive) running.value = true
                    status.value = err
                }
            }
            // Optional FileHome access alerts.
            if (engine.alertStorage) {
                launch {
                    val sharing = SharingManager(this@TelegramBotService, paths)
                    lastActivityLine = sharing.activityLines(500).size
                    while (isActive && !stop.get()) {
                        delay(15_000)
                        val lines = sharing.activityLines(500)
                        if (lines.size > lastActivityLine) {
                            val fresh = lines.drop(lastActivityLine).takeLast(10)
                            lastActivityLine = lines.size
                            if (fresh.isNotEmpty()) {
                                runCatching {
                                    engine.sendLong(
                                        engine.adminChatId.toLong(),
                                        "Storage access:\n" + fresh.joinToString("\n"),
                                    )
                                }
                            }
                        } else if (lines.size < lastActivityLine) {
                            lastActivityLine = lines.size
                        }
                    }
                }
            }
            poller.join()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stop.set(true)
        running.value = false
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
