package dev.ossavemu.backlog.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.ossavemu.backlog.core.Alarm
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** An occurrence is due: notify, ring for 5 s, chain the next one, and tell the hub. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(AlarmScheduler.EXTRA_ID) ?: return
        val at = intent.getLongExtra(AlarmScheduler.EXTRA_AT, System.currentTimeMillis())
        val title = intent.getStringExtra(AlarmScheduler.EXTRA_TITLE).orEmpty()
        val body = intent.getStringExtra(AlarmScheduler.EXTRA_BODY).orEmpty()
        val ring = intent.getBooleanExtra(AlarmScheduler.EXTRA_RING, true)
        val later = intent.getLongArrayExtra(AlarmScheduler.EXTRA_LATER)?.toList().orEmpty()

        val app = context.applicationContext as BacklogApp
        val scheduler = app.alarmScheduler
        scheduler.markFired(id, at)
        AlarmNotifier(context).post(id, title, body, ring)

        // Recurring: the next occurrence is scheduled now, so it rings even if the hub stays away.
        later.firstOrNull { it > System.currentTimeMillis() }?.let { next ->
            scheduler.set(Alarm(id, title, body, ring = ring, createdBy = "", createdAt = 0, upcoming = later), next, later.filter { it > next })
        }

        // Keep the receiver alive while it rings and reports back (the system allows about 10 s).
        val pending = goAsync()
        val rang = CompletableDeferred<Unit>()
        if (ring) Ringer.ring(context, onDone = { rang.complete(Unit) }) else rang.complete(Unit)
        CoroutineScope(Dispatchers.IO).launch {
            withTimeoutOrNull(REPORT_TIMEOUT_MILLIS) { app.container.alarmFired(id, at) }
            withTimeoutOrNull(REPORT_TIMEOUT_MILLIS) { rang.await() }
            pending.finish()
        }
    }

    private companion object {
        const val REPORT_TIMEOUT_MILLIS = 8_000L
    }
}
