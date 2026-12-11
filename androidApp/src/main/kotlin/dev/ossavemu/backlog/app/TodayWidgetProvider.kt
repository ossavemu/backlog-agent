package dev.ossavemu.backlog.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import dev.ossavemu.backlog.core.SourceKind
import dev.ossavemu.backlog.core.SqlTaskSource
import dev.ossavemu.backlog.core.Stage
import dev.ossavemu.backlog.core.dueInDays
import dev.ossavemu.backlog.core.stageOf
import dev.ossavemu.backlog.db.TaskDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * Home-screen widget: the phone's open tasks, soonest due first. It reads the local
 * database directly (Jira/Mac need the network and live in the app's sync), and
 * refreshes on the system period, when placed, and whenever the app comes forward.
 */
class TodayWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val text = loadText(context)
        for (id in appWidgetIds) {
            val views = RemoteViews(context.packageName, R.layout.widget_today).apply {
                setTextViewText(R.id.widget_tasks, text)
                setOnClickPendingIntent(
                    R.layout.widget_today,
                    PendingIntent.getActivity(
                        context, 7,
                        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )
            }
            appWidgetManager.updateAppWidget(id, views)
        }
    }

    companion object {
        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, TodayWidgetProvider::class.java))
            if (ids.isNotEmpty()) {
                val intent = Intent(context, TodayWidgetProvider::class.java)
                    .setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                context.sendBroadcast(intent)
            }
        }

        private fun loadText(context: Context): String = runCatching {
            val now = System.currentTimeMillis()
            val db = TaskDb(AndroidSqliteDriver(TaskDb.Schema, context.applicationContext, "phone-tasks.db"))
            val open = runBlocking(Dispatchers.IO) { SqlTaskSource(db, SourceKind.PHONE, Dispatchers.IO).list() }
                .filter { stageOf(it.status) != Stage.DONE }
                .sortedWith(compareBy({ it.dueAt == null }, { it.dueAt ?: Long.MAX_VALUE }, { -it.updatedAt }))
            if (open.isEmpty()) {
                "Nada pendiente en Celular. Toca para crear."
            } else {
                open.take(5).joinToString("\n") { task ->
                    val due = task.dueAt?.let { dueInDays(it, now) }
                    val suffix = when {
                        due == null -> ""
                        due < 0 -> " · vencida"
                        due == 0L -> " · hoy"
                        due == 1L -> " · mañana"
                        else -> " · en ${due}d"
                    }
                    "• ${task.title}$suffix"
                } + if (open.size > 5) "\n…y ${open.size - 5} más" else ""
            }
        }.getOrElse { "Abre la app para sincronizar" }
    }
}
