package dev.ossavemu.backlog.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Keeps the long poll to the hub alive with the app closed, so an alarm Claude schedules for
 * "in 5 seconds" reaches AlarmManager in time. Shows a silent, low-priority ongoing notification,
 * as Android requires.
 */
class HubListenerService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Escucha del hub", NotificationManager.IMPORTANCE_MIN))
        val n: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_camel)
            .setContentTitle("Escuchando avisos de Claude")
            .setOngoing(true)
            .setSilent(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(ID, n)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val c = (application as BacklogApp).container
        c.keepListening = true
        c.startListening()
        return START_STICKY
    }

    override fun onDestroy() {
        (application as BacklogApp).container.keepListening = false
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "hub_listener"
        private const val ID = 42

        fun start(context: Context) = ContextCompat.startForegroundService(context, Intent(context, HubListenerService::class.java))
    }
}
