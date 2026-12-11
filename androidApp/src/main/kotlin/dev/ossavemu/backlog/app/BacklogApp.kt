package dev.ossavemu.backlog.app

import android.app.Application
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import dev.ossavemu.backlog.db.TaskDb
import dev.ossavemu.backlog.ui.AndroidKeyValueStore
import dev.ossavemu.backlog.ui.AppSettings
import dev.ossavemu.backlog.ui.BacklogContainer

class BacklogApp : Application() {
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
        )
    }
}
