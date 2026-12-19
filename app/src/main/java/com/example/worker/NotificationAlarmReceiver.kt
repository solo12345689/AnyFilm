package com.example.worker

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ensures 3-hour notification checks still fire when the app is closed or after device reboot,
 * by using AlarmManager.setAndAllowWhileIdle to trigger an immediate WorkManager run.
 */
class NotificationAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action
        when (action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                RecommendationAndUpdateWorker.schedule(context)
            }
            ACTION_CHECK_NOTIFICATIONS,
            Intent.ACTION_SCREEN_ON,
            Intent.ACTION_USER_PRESENT,
            Intent.ACTION_USER_UNLOCKED -> {
                RecommendationAndUpdateWorker.enqueueImmediateCheck(context)
                scheduleNextAlarm(context)
            }
        }
    }

    companion object {
        const val ACTION_CHECK_NOTIFICATIONS = "com.example.worker.ACTION_CHECK_NOTIFICATIONS"
        private const val REQUEST_CODE = 9201
        private const val INTERVAL_MS = 2L * 60 * 60 * 1000 // 2 hours
        private val isScreenReceiverRegistered = AtomicBoolean(false)

        fun registerScreenReceiver(context: Context) {
            if (!isScreenReceiverRegistered.compareAndSet(false, true)) return
            val appCtx = context.applicationContext
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    addAction(Intent.ACTION_USER_UNLOCKED)
                }
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    appCtx.registerReceiver(NotificationAlarmReceiver(), filter, Context.RECEIVER_EXPORTED)
                } else {
                    appCtx.registerReceiver(NotificationAlarmReceiver(), filter)
                }
            } catch (_: Exception) {
                isScreenReceiverRegistered.set(false)
            }
        }

        fun scheduleNextAlarm(context: Context, delayMs: Long = INTERVAL_MS) {
            try {
                val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
                val intent = Intent(context.applicationContext, NotificationAlarmReceiver::class.java).apply {
                    action = ACTION_CHECK_NOTIFICATIONS
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                val pendingIntent = PendingIntent.getBroadcast(
                    context.applicationContext,
                    REQUEST_CODE,
                    intent,
                    flags
                )
                val triggerAt = SystemClock.elapsedRealtime() + delayMs.coerceAtLeast(60_000L)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    alarmManager.setAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        triggerAt,
                        pendingIntent
                    )
                } else {
                    alarmManager.set(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        triggerAt,
                        pendingIntent
                    )
                }
            } catch (_: Exception) {}
        }
    }
}
