package dev.ossavemu.backlog.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import dev.ossavemu.backlog.core.Alarm
import java.util.Calendar

/** Notification actions: push a fired alarm one hour ahead, or to tomorrow at 9:00. */
class SnoozeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val body = intent.getStringExtra(EXTRA_BODY).orEmpty()
        val ring = intent.getBooleanExtra(EXTRA_RING, true)
        val now = System.currentTimeMillis()
        val at = if (intent.getBooleanExtra(EXTRA_TOMORROW, false)) tomorrowNine(now) else now + intent.getLongExtra(EXTRA_DELAY_MS, 3_600_000L)
        val app = context.applicationContext as BacklogApp
        app.alarmScheduler.set(Alarm(id, title, body, ring = ring, createdBy = "", createdAt = 0), at, emptyList())
        NotificationManagerCompat.from(context).cancel(id.hashCode())
    }

    companion object {
        const val EXTRA_ID = "snooze_id"
        const val EXTRA_TITLE = "snooze_title"
        const val EXTRA_BODY = "snooze_body"
        const val EXTRA_RING = "snooze_ring"
        const val EXTRA_DELAY_MS = "snooze_delay_ms"
        const val EXTRA_TOMORROW = "snooze_tomorrow"

        /** Next 9:00 local (tomorrow if today's already passed). */
        fun tomorrowNine(now: Long): Long = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 9)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= now) add(Calendar.DAY_OF_YEAR, 1)
        }.timeInMillis
    }
}
