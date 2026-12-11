package dev.ossavemu.backlog.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import dev.ossavemu.backlog.core.Alarm
import dev.ossavemu.backlog.core.AlarmBoard
import dev.ossavemu.backlog.core.AppJson
import dev.ossavemu.backlog.ui.AlarmHost
import kotlinx.serialization.builtins.ListSerializer

/**
 * Hands the hub's alarms to AlarmManager (exact, allowed while idle), so they fire with the app
 * closed and the Mac asleep. Keeps the last list on disk to reschedule after a reboot, and the
 * occurrences already rung so a late resync never rings one twice.
 */
class AlarmScheduler(private val context: Context) : AlarmHost {
    private val am = context.getSystemService(AlarmManager::class.java)
    private val prefs = context.getSharedPreferences("alarms", Context.MODE_PRIVATE)

    override fun schedule(alarms: List<Alarm>) {
        val now = System.currentTimeMillis()
        val keep = mutableSetOf<String>()
        for (a in alarms) {
            val next = a.upcoming.firstOrNull { it >= now - AlarmBoard.GRACE_MILLIS && !wasFired(a.id, it) } ?: continue
            set(a, next, a.upcoming.filter { it > next })
            keep += a.id
        }
        (prefs.getStringSet(IDS, emptySet()).orEmpty() - keep).forEach(::cancel)
        prefs.edit()
            .putStringSet(IDS, keep)
            .putString(CACHE, AppJson.encodeToString(ListSerializer(Alarm.serializer()), alarms))
            .apply()
    }

    /** After a reboot, before the hub is reachable: schedule from the last list we had. */
    fun rescheduleFromCache() {
        val raw = prefs.getString(CACHE, null) ?: return
        runCatching { AppJson.decodeFromString(ListSerializer(Alarm.serializer()), raw) }.onSuccess(::schedule)
    }

    /** Schedules one occurrence; [later] rides along so a recurring alarm can chain offline. */
    fun set(a: Alarm, at: Long, later: List<Long>) {
        val intent = Intent(context, AlarmReceiver::class.java)
            .putExtra(EXTRA_ID, a.id)
            .putExtra(EXTRA_AT, at)
            .putExtra(EXTRA_TITLE, a.title)
            .putExtra(EXTRA_BODY, a.body)
            .putExtra(EXTRA_RING, a.ring)
            .putExtra(EXTRA_LATER, later.toLongArray())
        val pi = PendingIntent.getBroadcast(context, a.id.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val trigger = maxOf(at, System.currentTimeMillis() + 100)
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi)
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi)
        }
    }

    private fun cancel(id: String) {
        val pi = PendingIntent.getBroadcast(
            context, id.hashCode(), Intent(context, AlarmReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
        ) ?: return
        am.cancel(pi)
        pi.cancel()
    }

    fun markFired(id: String, at: Long) {
        val fired = (prefs.getStringSet(FIRED, emptySet()).orEmpty() + "$id@$at").toList().takeLast(FIRED_KEEP).toSet()
        prefs.edit().putStringSet(FIRED, fired).apply()
    }

    private fun wasFired(id: String, at: Long) = "$id@$at" in prefs.getStringSet(FIRED, emptySet()).orEmpty()

    override fun ringTest() = Ringer.ring(context, onDone = {})

    companion object {
        const val EXTRA_ID = "alarm_id"
        const val EXTRA_AT = "alarm_at"
        const val EXTRA_TITLE = "alarm_title"
        const val EXTRA_BODY = "alarm_body"
        const val EXTRA_RING = "alarm_ring"
        const val EXTRA_LATER = "alarm_later"
        private const val IDS = "scheduled_ids"
        private const val CACHE = "last_alarms"
        private const val FIRED = "fired"
        private const val FIRED_KEEP = 200
    }
}
