package dev.ossavemu.backlog.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** AlarmManager forgets everything on reboot: reschedule from the last list and listen again. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        (context.applicationContext as BacklogApp).alarmScheduler.rescheduleFromCache()
        HubListenerService.start(context)
    }
}
