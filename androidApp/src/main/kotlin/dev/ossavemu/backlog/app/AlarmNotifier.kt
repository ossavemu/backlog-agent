package dev.ossavemu.backlog.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * Heads-up notification for an alarm. Ringing alarms use a silent channel (the [Ringer] plays the
 * 5 s alarm sound); the others use the default notification sound.
 */
class AlarmNotifier(private val context: Context) {
    fun ensureChannels() {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_RING, "Alarmas (timbre)", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Avisos que timbran 5 segundos"
                setSound(null, null)
                enableVibration(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_QUIET, "Avisos", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Avisos programados sin timbre"
            },
        )
    }

    fun post(id: String, title: String, body: String, ring: Boolean) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val open = PendingIntent.getActivity(
            context, 1,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        fun snooze(tomorrow: Boolean, delayMs: Long, requestCode: Int) = PendingIntent.getBroadcast(
            context, requestCode,
            Intent(context, SnoozeReceiver::class.java)
                .putExtra(SnoozeReceiver.EXTRA_ID, id)
                .putExtra(SnoozeReceiver.EXTRA_TITLE, title)
                .putExtra(SnoozeReceiver.EXTRA_BODY, body)
                .putExtra(SnoozeReceiver.EXTRA_RING, ring)
                .putExtra(SnoozeReceiver.EXTRA_TOMORROW, tomorrow)
                .putExtra(SnoozeReceiver.EXTRA_DELAY_MS, delayMs),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(context, if (ring) CH_RING else CH_QUIET)
            .setSmallIcon(R.drawable.ic_stat_camel)
            .setContentTitle(title)
            .setContentText(body.ifBlank { null })
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setContentIntent(open)
            .setAutoCancel(true)
            .addAction(0, "Posponer 1 h", snooze(tomorrow = false, delayMs = 3_600_000L, requestCode = id.hashCode()))
            .addAction(0, "Mañana 9:00", snooze(tomorrow = true, delayMs = 0L, requestCode = id.hashCode() + 1))
            .build()
        NotificationManagerCompat.from(context).notify(id.hashCode(), n)
    }

    private companion object {
        const val CH_RING = "alarms_ring"
        const val CH_QUIET = "alarms_quiet"
    }
}
