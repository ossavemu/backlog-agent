package dev.ossavemu.backlog.core

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.ossavemu.backlog.db.TaskDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DueSearchStaleTest {

    private fun item(
        id: String = "t1",
        title: String = "Tarea",
        status: String = "Por hacer",
        updatedAt: Long = 0,
        dueAt: Long? = null,
        description: String = "",
        comments: List<TaskComment> = emptyList(),
    ) = TaskItem(id, title, description, status, SourceKind.PHONE, updatedAt = updatedAt, dueAt = dueAt, comments = comments)

    @Test
    fun searchMatchesTitleDescriptionCommentsAndRefCaseInsensitively() {
        val task = item(title = "Revisar factura", description = "del proveedor", comments = listOf(TaskComment("Ana", 1, "ojo con el vencimiento")))
        assertTrue(task.matchesQuery("FACTURA"))
        assertTrue(task.matchesQuery("proveedor"))
        assertTrue(task.matchesQuery("vencimiento"))
        assertTrue(task.matchesQuery("t1"))
        assertTrue(task.matchesQuery("  "))
        assertFalse(task.matchesQuery("nomina"))
    }

    @Test
    fun dueSoonIncludesOverdueAndWeekAheadButNotDoneOrFarFuture() {
        val now = 100L * DAY_MILLIS
        val items = listOf(
            item(id = "overdue", dueAt = now - 2 * DAY_MILLIS),
            item(id = "today", dueAt = now + 3_600_000),
            item(id = "week", dueAt = now + 6 * DAY_MILLIS),
            item(id = "far", dueAt = now + 30 * DAY_MILLIS),
            item(id = "done", status = "Finalizado", dueAt = now),
            item(id = "none"),
        )
        assertEquals(listOf("overdue", "today", "week"), dueSoon(items, now).map { it.id })
    }

    @Test
    fun staleInProgressOnlyFlagsOldDoingOrReview() {
        val now = 100L * DAY_MILLIS
        val items = listOf(
            item(id = "stale", status = "En curso", updatedAt = now - 9 * DAY_MILLIS),
            item(id = "review-stale", status = "En revisión", updatedAt = now - 8 * DAY_MILLIS),
            item(id = "fresh", status = "En curso", updatedAt = now - DAY_MILLIS),
            item(id = "todo-old", status = "Por hacer", updatedAt = now - 30 * DAY_MILLIS),
            item(id = "done-old", status = "Finalizado", updatedAt = now - 30 * DAY_MILLIS),
            item(id = "unknown-age", status = "En curso", updatedAt = 0),
        )
        assertEquals(listOf("stale", "review-stale"), staleInProgress(items, now).map { it.id })
    }

    @Test
    fun dueDateSurvivesSqliteRoundTrip() = runBlocking {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), TaskDb.Schema)
        val source = SqlTaskSource(TaskDb(driver), SourceKind.PHONE, Dispatchers.IO)
        val due = 176_000_000_000L
        val created = source.create(NewTask("Con vencimiento", dueAt = due))
        assertEquals(due, created.dueAt)
        assertEquals(due, source.list().single().dueAt)
        assertEquals(null, source.create(NewTask("Sin vencimiento")).dueAt)
    }
}
