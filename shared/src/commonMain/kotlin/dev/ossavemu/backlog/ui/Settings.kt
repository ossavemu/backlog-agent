package dev.ossavemu.backlog.ui

import dev.ossavemu.backlog.core.JiraConfig
import dev.ossavemu.backlog.core.MacConfig

data class AppSettings(
    val jiraBaseUrl: String = "",
    val jiraEmail: String = "",
    val jiraToken: String = "",
    val jiraProject: String = "SCRUM",
    val jiraJql: String = DEFAULT_JQL,
    val macUrl: String = "",
    val macToken: String = "",
    /** Away from home: off by default; when on, the hub is also reached through its Cloudflare tunnel. */
    val remoteOn: Boolean = false,
    val remoteUrl: String = "",
    val remoteKey: String = "",
) {
    val jira get() = JiraConfig(jiraBaseUrl, jiraEmail, jiraToken, jiraProject, jiraJql)
    val mac get() = MacConfig(macUrl, macToken)

    companion object {
        const val DEFAULT_JQL = "assignee = currentUser() AND statusCategory != Done ORDER BY updated DESC"
    }
}

/** Platform key-value storage (SharedPreferences on Android, NSUserDefaults on iOS). */
interface KeyValueStore {
    fun get(key: String): String?
    fun putAll(values: Map<String, String>)
}

/** Saved settings win; [defaults] fill the gaps (debug Android builds take them from .env). */
class SettingsStore(private val kv: KeyValueStore, private val defaults: AppSettings) {
    fun load() = AppSettings(
        jiraBaseUrl = kv.get("jira_base_url") ?: defaults.jiraBaseUrl,
        jiraEmail = kv.get("jira_email") ?: defaults.jiraEmail,
        jiraToken = kv.get("jira_token") ?: defaults.jiraToken,
        jiraProject = kv.get("jira_project") ?: defaults.jiraProject.ifBlank { "SCRUM" },
        jiraJql = kv.get("jira_jql") ?: defaults.jiraJql.ifBlank { AppSettings.DEFAULT_JQL },
        macUrl = kv.get("mac_url") ?: defaults.macUrl,
        macToken = kv.get("mac_token") ?: defaults.macToken,
        remoteOn = kv.get("remote_on") == "true",
        remoteUrl = kv.get("remote_url").orEmpty(),
        remoteKey = kv.get("remote_key").orEmpty(),
    )

    fun save(s: AppSettings) = kv.putAll(
        mapOf(
            "jira_base_url" to s.jiraBaseUrl.trim(),
            "jira_email" to s.jiraEmail.trim(),
            "jira_token" to s.jiraToken.trim(),
            "jira_project" to s.jiraProject.trim(),
            "jira_jql" to s.jiraJql.trim(),
            "mac_url" to s.macUrl.trim(),
            "mac_token" to s.macToken.trim(),
            "remote_on" to s.remoteOn.toString(),
            "remote_url" to s.remoteUrl.trim(),
            "remote_key" to s.remoteKey.trim(),
        ),
    )
}
