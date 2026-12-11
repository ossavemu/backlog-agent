package dev.ossavemu.backlog.ui

import app.cash.sqldelight.db.SqlDriver
import dev.ossavemu.backlog.core.AuditLog
import dev.ossavemu.backlog.core.AuditedTaskSource
import dev.ossavemu.backlog.core.JiraSource
import dev.ossavemu.backlog.core.MacSource
import dev.ossavemu.backlog.core.NewTask
import dev.ossavemu.backlog.core.SourceKind
import dev.ossavemu.backlog.core.SqlTaskSource
import dev.ossavemu.backlog.core.TaskSource
import dev.ossavemu.backlog.core.newHttpClient
import dev.ossavemu.backlog.db.TaskDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

private val PHONE_SEED = listOf(
    NewTask("Probar la app en el celular", "Tarea de ejemplo guardada en este dispositivo."),
    NewTask("Configurar Jira y el Mac en Ajustes"),
)

/**
 * Wires the three task repositories. The phone database is the device itself; every action
 * on any source (Jira and Mac included) is recorded in the phone's audit table.
 */
class BacklogContainer(driver: SqlDriver, kv: KeyValueStore, defaults: AppSettings) {
    private val db = TaskDb(driver)
    private val http = newHttpClient()
    val settings = SettingsStore(kv, defaults)
    val audit = AuditLog(db, actor = "phone", io = Dispatchers.IO)

    private val phone: TaskSource = AuditedTaskSource(
        SqlTaskSource(db, SourceKind.PHONE, Dispatchers.IO, PHONE_SEED),
        audit,
    )

    fun sources(): Map<SourceKind, TaskSource> {
        val s = settings.load()
        return mapOf(
            SourceKind.JIRA to AuditedTaskSource(JiraSource(http, s.jira), audit),
            SourceKind.MAC to AuditedTaskSource(MacSource(http, s.mac), audit),
            SourceKind.PHONE to phone,
        )
    }

    /** Saves settings and records which fields changed (never their values). */
    suspend fun saveSettings(new: AppSettings) {
        val old = settings.load()
        settings.save(new)
        val changed = listOfNotNull(
            "jira_base_url".takeIf { old.jiraBaseUrl != new.jiraBaseUrl },
            "jira_email".takeIf { old.jiraEmail != new.jiraEmail },
            "jira_token".takeIf { old.jiraToken != new.jiraToken },
            "jira_project".takeIf { old.jiraProject != new.jiraProject },
            "jira_jql".takeIf { old.jiraJql != new.jiraJql },
            "mac_url".takeIf { old.macUrl != new.macUrl },
            "mac_token".takeIf { old.macToken != new.macToken },
        )
        audit.record("APP", "settings_saved", detail = "changed=${changed.joinToString()}")
    }
}
