package com.example.worker

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock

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
            ACTION_CHECK_NOTIFICATIONS -> {
                RecommendationAndUpdateWorker.enqueueImmediateCheck(context)
                scheduleNextAlarm(context)
            }
        }
    }

    companion object {
        const val ACTION_CHECK_NOTIFICATIONS = "com.example.worker.ACTION_CHECK_NOTIFICATIONS"
        private const val REQUEST_CODE = 9201
        private const val INTERVAL_MS = 3L * 60 * 60 * 1000 // 3 hours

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
