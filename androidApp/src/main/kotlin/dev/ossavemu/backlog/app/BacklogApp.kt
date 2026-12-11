package dev.ossavemu.backlog.app

import android.app.Application
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import dev.ossavemu.backlog.db.TaskDb
import dev.ossavemu.backlog.ui.AndroidKeyValueStore
import dev.ossavemu.backlog.ui.AppSettings
import dev.ossavemu.backlog.ui.BacklogContainer

class BacklogApp : Application() {
    val alarmScheduler by lazy { AlarmScheduler(this) }

    val container by lazy {
        BacklogContainer(
            driver = AndroidSqliteDriver(TaskDb.Schema, this, "phone-tasks.db"),
            kv = AndroidKeyValueStore(this),
            // Debug builds: values from the repo's .env. Release builds: empty.
            defaults = AppSettings(
                jiraBaseUrl = BuildConfig.JIRA_BASE_URL,
                jiraEmail = BuildConfig.JIRA_EMAIL,
                jiraToken = BuildConfig.JIRA_API_TOKEN,
                jiraProject = BuildConfig.JIRA_PROJECT,
                jiraJql = BuildConfig.JIRA_JQL,
                macUrl = BuildConfig.MAC_SERVER_URL,
                macToken = BuildConfig.MAC_SERVER_TOKEN,
            ),
        ).also { c ->
            val notifier = ReportNotifier(this).apply { ensureChannel() }
            c.notifier = notifier::post
            val pair = PairNotifier(this).apply { ensureChannel() }
            c.pairNotifier = pair::post
            AlarmNotifier(this).ensureChannels()
            c.alarmHost = alarmScheduler
        }
    }

    override fun onCreate() {
        super.onCreate()
        ReportWorker.schedule(this)
    }
}
