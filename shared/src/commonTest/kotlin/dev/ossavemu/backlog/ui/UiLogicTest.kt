package dev.ossavemu.backlog.ui

import dev.ossavemu.backlog.core.NewRoutine
import dev.ossavemu.backlog.core.Routine
import dev.ossavemu.backlog.core.SourceKind
import dev.ossavemu.backlog.core.TaskItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private class FakeKv : KeyValueStore {
    val map = mutableMapOf<String, String>()
    override fun get(key: String): String? = map[key]
    override fun putAll(values: Map<String, String>) { map.putAll(values) }
}

class UiLogicTest {

    @Test
    fun settingsRoundTripKeepsValuesAndTrims() {
        val kv = FakeKv()
        val store = SettingsStore(kv, AppSettings())
        store.save(AppSettings(jiraBaseUrl = " https://x.atlassian.net ", jiraEmail = "a@b.c", macToken = "tok", remoteOn = true))
        val loaded = store.load()
        assertEquals("https://x.atlassian.net", loaded.jiraBaseUrl)
        assertEquals("a@b.c", loaded.jiraEmail)
        assertEquals("tok", loaded.macToken)
        assertTrue(loaded.remoteOn)
        // Never-touched secret keeps its default empty value.
        assertEquals("", kv.get("remote_key") ?: "")
    }

    @Test
    fun settingsFallBackToDefaultsWhenNothingStored() {
        val store = SettingsStore(FakeKv(), AppSettings(jiraProject = "ABC", jiraJql = "mine"))
        val loaded = store.load()
        assertEquals("ABC", loaded.jiraProject)
        assertEquals("mine", loaded.jiraJql)
        assertEquals("SCRUM", SettingsStore(FakeKv(), AppSettings(jiraProject = "")).load().jiraProject)
    }

    private fun routine(enabled: Boolean = true, version: Long = 2, synced: Long = 2) = Routine(
        id = "r1", name = "N", schedule = "0 8 * * *", prompt = "p", enabled = enabled,
        createdBy = "phone", createdAt = 0, updatedAt = 0, version = version, syncedVersion = synced,
    )

    @Test
    fun routineStatusCoversSavingNoSessionAndPendingSync() {
        assertEquals("Guardando…", routineStatus(routine(), saving = true))
        assertEquals("Sin sesión: corre cuando abras una", routineStatus(routine(), saving = false, sessionLive = false))
        assertEquals("Esperando a que la sesión la tome", routineStatus(routine(synced = 1), saving = false))
        assertEquals("En la sesión de Claude", routineStatus(routine(), saving = false))
        assertEquals("Pausada en la sesión", routineStatus(routine(enabled = false), saving = false))
    }

    @Test
    fun taskPromptCarriesRefTitleAndHubInstructions() {
        val item = TaskItem(id = "SCRUM-7", title = "Arreglar el login", status = "Por hacer", source = SourceKind.JIRA)
        val prompt = taskPrompt(item)
        assertTrue(prompt.contains("- Título: Arreglar el login"))
        assertTrue(prompt.contains("SCRUM-7"))
        assertTrue(prompt.contains("nunca imprimas el token"))
    }

    @Test
    fun exampleRoutineIsAValidWeekdayMorningCron() {
        val r: NewRoutine = ExampleRoutine
        assertEquals("0 8 * * 1-5", r.schedule)
        assertTrue(r.prompt.contains("Vencidas"))
    }
}
