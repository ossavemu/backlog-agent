package dev.ossavemu.backlog.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TaskRefTest {
    @Test
    fun aTaskAlwaysGetsTheSameFourCharacterTag() {
        val a = TaskRef.of(SourceKind.JIRA, "SCRUM-12")
        assertEquals(a, TaskRef.of(SourceKind.JIRA, "SCRUM-12"))
        assertTrue(Regex("""^\[jira:[a-z0-9]{4}]$""").matches(a.toString()), a.toString())
        assertEquals("cel", TaskRef.of(SourceKind.PHONE, "x").scheme.key)
        // Same id in two sources is two different tasks.
        assertTrue(TaskRef.of(SourceKind.MAC, "SCRUM-12") != a)
    }

    @Test
    fun parsesWithOrWithoutBracketsAndRejectsLookalikes() {
        assertEquals(TaskRef(RefScheme.OTHER_PC, "ab12"), TaskRef.parse("[otherpc:ab12]"))
        assertEquals(TaskRef(RefScheme.MAC, "0z9q"), TaskRef.parse("mac:0z9q"))
        listOf("[jira:AB12]", "[jira:ab1]", "[jira:ab123]", "[slack:ab12]", "jira-ab12").forEach { assertNull(TaskRef.parse(it), it) }
        assertFailsWith<IllegalArgumentException> { TaskRef(RefScheme.MAC, "ABCD") }
    }

    @Test
    fun findsEveryTagInsideFreeText() {
        val text = "[jira:k2x7] listo; sigue [cel:00aa]. No es tag: [jira:K2X7]"
        val found = TaskRef.findAll(text)
        assertEquals(listOf("[jira:k2x7]", "[cel:00aa]"), found.map { it.second.toString() })
        assertEquals("[jira:k2x7]", text.substring(found.first().first))
    }

    @Test
    fun aReportIsAboutTheTagsItWritesAndTheTaskItNames() {
        val jira = TaskRef.of(SourceKind.JIRA, "SCRUM-12")
        val r = Report(1, 0, "agent", ReportKind.PROGRESS, "$jira tests en verde", "ver también [mac:ab12]", "jira", "SCRUM-12")
        assertEquals(setOf(jira, TaskRef(RefScheme.MAC, "ab12")), r.refs())
    }

    @Test
    fun theNewestReportWinsPerTask() {
        val t = TaskRef.of(SourceKind.MAC, "m1")
        val old = Report(1, 0, "agent", ReportKind.PROGRESS, "$t empecé", "")
        val new = Report(2, 0, "agent", ReportKind.QUESTION, "$t ¿uso la rama main?", "")
        assertEquals(ReportKind.QUESTION, latestReportByRef(listOf(old, new))[t]?.kind)
    }

    @Test
    fun codesSpreadWellOverARealisticBacklog() {
        val codes = (1..500).map { TaskRef.of(SourceKind.JIRA, "SCRUM-$it").code }.toSet()
        assertTrue(codes.size >= 498, "collisions: ${500 - codes.size}")
    }
}
