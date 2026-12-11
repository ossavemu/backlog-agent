package dev.ossavemu.backlog.core

import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** Read-only check against a real Jira site. Skipped unless run with -PjiraLive. */
class JiraSourceLiveTest {
    @Test
    fun listsAssignedIssuesAndTheirTransitions() {
        if (System.getProperty("jiraLive") != "true") return
        val env = File(System.getProperty("envFile")).readLines()
            .filter { "=" in it && !it.trimStart().startsWith("#") }
            .associate { it.substringBefore("=").trim() to it.substringAfter("=").trim() }
        val source = JiraSource(
            newHttpClient(),
            JiraConfig(
                env.getValue("JIRA_BASE_URL"), env.getValue("JIRA_EMAIL"), env.getValue("JIRA_API_TOKEN"),
                env.getValue("JIRA_PROJECT"), env.getValue("JIRA_JQL"),
            ),
        )
        runBlocking {
            val tasks = source.list()
            println("jira-live: issues=${tasks.size} statuses=${tasks.map { it.status }.distinct()}")
            assertTrue(tasks.all { it.id.isNotBlank() && it.title.isNotBlank() })
            tasks.firstOrNull()?.let { println("jira-live: transitions of first=${source.statuses(it.id).size}") }
        }
    }
}
