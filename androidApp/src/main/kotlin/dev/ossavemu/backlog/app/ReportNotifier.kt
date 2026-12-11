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
import dev.ossavemu.backlog.core.Report
import dev.ossavemu.backlog.core.ReportKind

const val EXTRA_OPEN_FEED = "open_feed"
private const val CHANNEL_ID = "claude_reports"
private const val SUMMARY_ID = 1

/** Posts Claude's new reports as one notification that opens the feed. */
class ReportNotifier(private val context: Context) {

    fun ensureChannel() {
        val channel = NotificationChannel(CHANNEL_ID, "Avances de Claude", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Lo que reporta Claude mientras trabaja en tus tareas"
        }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    fun post(reports: List<Report>) {
        if (reports.isEmpty()) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_OPEN_FEED, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val last = reports.last()
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_camel)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
        if (reports.size == 1) {
            builder.setContentTitle("${last.kind.label()}: ${last.title}")
            if (last.body.isNotBlank()) {
                builder.setContentText(last.body).setStyle(NotificationCompat.BigTextStyle().bigText(last.body))
            }
        } else {
            val inbox = NotificationCompat.InboxStyle()
            reports.takeLast(6).forEach { inbox.addLine("${it.kind.label()}: ${it.title}") }
            builder.setContentTitle("Claude reportó ${reports.size} avances")
                .setContentText("${last.kind.label()}: ${last.title}")
                .setStyle(inbox)
        }
        // Blocked and question reports wait on the user: make them stand out.
        if (reports.any { it.kind == ReportKind.BLOCKED || it.kind == ReportKind.QUESTION }) {
            builder.setPriority(NotificationCompat.PRIORITY_HIGH)
        }
        NotificationManagerCompat.from(context).notify(SUMMARY_ID, builder.build())
    }
}

private fun ReportKind.label() = when (this) {
    ReportKind.PROGRESS -> "Avance"
    ReportKind.DONE -> "Hecho"
    ReportKind.BLOCKED -> "Bloqueado"
    ReportKind.QUESTION -> "Pregunta"
}
