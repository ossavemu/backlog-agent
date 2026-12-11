package dev.ossavemu.backlog.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A source whose calls can be held open ([gate]) or made to fail ([failNext]). */
private class ControlledSource(override val kind: SourceKind, initial: List<String>) : TaskSource {
    val items = initial.mapIndexed { i, t -> TaskItem("t$i", t, status = "Por hacer", source = kind) }.toMutableList()
    var gate: CompletableDeferred<Unit>? = null
    var failNext = false
    val deleted = mutableListOf<String>()

    private suspend fun step() {
        gate?.await()
        if (failNext) { failNext = false; throw TaskSourceException("servidor caído") }
    }
    override suspend fun list(): List<TaskItem> { step(); return items.toList() }
    override suspend fun create(task: NewTask): TaskItem {
        step(); return TaskItem("real-${items.size}", task.title, task.description, "Por hacer", kind).also { items.add(0, it) }
    }
    override suspend fun statuses(id: String) = LOCAL_STATUSES
    override suspend fun setStatus(id: String, status: String): TaskItem {
        step(); val i = items.indexOfFirst { it.id == id }
        return items[i].copy(status = status).also { items[i] = it }
    }
    override suspend fun delete(id: String) { step(); items.removeAll { it.id == id }; deleted += id }
}

@OptIn(ExperimentalCoroutinesApi::class)
class TaskStoreTest {
    private fun TestScope.store(src: ControlledSource) =
        TaskStore(this, { SourceKind.entries.associateWith { if (it == src.kind) src else ControlledSource(it, emptyList()) } })

    private fun TaskStore.rows(kind: SourceKind) = state.value.sources.getValue(kind).rows

    @Test
    fun moveShowsTheNewStatusBeforeTheServerAnswers() = runTest {
        val src = ControlledSource(SourceKind.MAC, listOf("A"))
        val store = store(src).apply { refresh(SourceKind.MAC) }
        advanceUntilIdle()
        val gate = CompletableDeferred<Unit>()
        src.gate = gate

        store.move(store.rows(SourceKind.MAC).single().item, "En curso")
        runCurrent()
        assertEquals("En curso" to Pending.MOVING, store.rows(SourceKind.MAC).single().let { it.item.status to it.pending })

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals("En curso" to null, store.rows(SourceKind.MAC).single().let { it.item.status to it.pending })
    }

    @Test
    fun failedMoveRollsBackAndExplains() = runTest {
        val src = ControlledSource(SourceKind.MAC, listOf("A"))
        val store = store(src).apply { refresh(SourceKind.MAC) }
        advanceUntilIdle()
        src.failNext = true

        store.move(store.rows(SourceKind.MAC).single().item, "Finalizado")
        advanceUntilIdle()
        assertEquals("Por hacer", store.rows(SourceKind.MAC).single().item.status)
        assertTrue(assertNotNull(store.state.value.notice).isError)
        assertTrue("Se revirtió" in assertNotNull(store.state.value.notice).message)
    }

    @Test
    fun createAppearsAtOnceThenSwapsToTheRealIdOrDisappearsOnFailure() = runTest {
        val src = ControlledSource(SourceKind.PHONE, emptyList())
        val store = store(src).apply { refresh(SourceKind.PHONE) }
        advanceUntilIdle()
        val gate = CompletableDeferred<Unit>()
        src.gate = gate

        store.create(SourceKind.PHONE, NewTask("Nueva"))
        runCurrent()
        val temp = store.rows(SourceKind.PHONE).single()
        assertTrue(temp.item.id.startsWith("tmp-"))
        assertEquals(Pending.CREATING, temp.pending)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals("real-0", store.rows(SourceKind.PHONE).single().item.id)

        src.gate = null
        src.failNext = true
        store.create(SourceKind.PHONE, NewTask("Falla"))
        advanceUntilIdle()
        assertEquals(listOf("Nueva"), store.rows(SourceKind.PHONE).map { it.item.title })
        assertTrue(assertNotNull(store.state.value.notice).isError)
    }

    @Test
    fun localDeleteCanBeUndoneWithinTheWindowAndIsCommittedAfterIt() = runTest {
        val src = ControlledSource(SourceKind.PHONE, listOf("A", "B"))
        val store = store(src).apply { refresh(SourceKind.PHONE) }
        advanceUntilIdle()

        val a = store.rows(SourceKind.PHONE).first().item
        store.delete(a)
        assertEquals(listOf("B"), store.rows(SourceKind.PHONE).map { it.item.title })
        assertTrue(assertNotNull(store.state.value.notice).canUndo)
        advanceTimeBy(4_000)
        store.undo()
        advanceUntilIdle()
        assertEquals(listOf("A", "B"), store.rows(SourceKind.PHONE).map { it.item.title })
        assertTrue(src.deleted.isEmpty())
        assertNull(store.state.value.notice)

        store.delete(a)
        advanceTimeBy(5_001)
        advanceUntilIdle()
        assertEquals(listOf("t0"), src.deleted)
    }

    @Test
    fun jiraDeleteIsImmediateAndRestoredIfItFails() = runTest {
        val src = ControlledSource(SourceKind.JIRA, listOf("Ticket"))
        val store = store(src).apply { refresh(SourceKind.JIRA) }
        advanceUntilIdle()
        src.failNext = true

        store.delete(store.rows(SourceKind.JIRA).single().item)
        assertTrue(store.rows(SourceKind.JIRA).isEmpty())
        advanceUntilIdle()
        assertEquals(listOf("Ticket"), store.rows(SourceKind.JIRA).map { it.item.title })
        assertTrue("Se restauró" in assertNotNull(store.state.value.notice).message)
    }

    @Test
    fun refreshDoesNotOverwriteAChangeStillInFlight() = runTest {
        val src = ControlledSource(SourceKind.MAC, listOf("A"))
        val store = store(src).apply { refresh(SourceKind.MAC) }
        advanceUntilIdle()
        val item = store.rows(SourceKind.MAC).single().item

        val hold = CompletableDeferred<Unit>()
        src.gate = hold
        store.move(item, "Finalizado")
        runCurrent()
        src.gate = null // the refresh's list() answers at once with the old status
        store.refresh(SourceKind.MAC)
        runCurrent()
        assertEquals("Finalizado", store.rows(SourceKind.MAC).single().item.status)

        hold.complete(Unit)
        advanceUntilIdle()
        assertEquals("Finalizado" to null, store.rows(SourceKind.MAC).single().let { it.item.status to it.pending })
    }

    @Test
    fun advanceMovesToTheNextStageAndStagesMapJiraNames() = runTest {
        assertEquals(Stage.REVIEW, stageOf("En revisión"))
        assertEquals(Stage.DOING, stageOf("En curso"))
        assertEquals(Stage.DONE, stageOf("Finalizado"))
        assertEquals(Stage.TODO, stageOf("Backlog"))
        val src = ControlledSource(SourceKind.MAC, listOf("A"))
        val store = store(src).apply { refresh(SourceKind.MAC) }
        advanceUntilIdle()
        assertTrue(store.advance(store.rows(SourceKind.MAC).single().item))
        advanceUntilIdle()
        assertEquals("En curso", store.rows(SourceKind.MAC).single().item.status)
    }

    /** Like Jira: the open list hides finished work and only a separate search returns it. */
    private class OpenOnlySource(override val kind: SourceKind) : TaskSource {
        val items = mutableListOf(TaskItem("j1", "Ticket", status = "En curso", source = kind, updatedAt = 1))
        override suspend fun list() = items.filter { stageOf(it.status) != Stage.DONE }
        override suspend fun listDone() = items.filter { stageOf(it.status) == Stage.DONE }
        override suspend fun create(task: NewTask) = throw TaskSourceException("no")
        override suspend fun statuses(id: String) = listOf("Finalizado")
        override suspend fun setStatus(id: String, status: String): TaskItem {
            val i = items.indexOfFirst { it.id == id }
            return items[i].copy(status = status, updatedAt = 2).also { items[i] = it }
        }
        override suspend fun delete(id: String) = Unit
    }

    @Test
    fun aFinishedTaskStaysFinishedAfterARefreshInsteadOfVanishing() = runTest {
        val src = OpenOnlySource(SourceKind.JIRA)
        val store = TaskStore(this, { SourceKind.entries.associateWith { if (it == src.kind) src else ControlledSource(it, emptyList()) } })
        store.refresh(SourceKind.JIRA)
        advanceUntilIdle()

        store.move(store.rows(SourceKind.JIRA).single().item, "Finalizado")
        advanceUntilIdle()
        assertEquals(listOf("j1"), store.state.value.sources.getValue(SourceKind.JIRA).done.map { it.id })

        // The refresh drops it from the open list, as the source does, and Finalizadas still has it.
        store.refresh(SourceKind.JIRA)
        store.refreshDone(SourceKind.JIRA)
        advanceUntilIdle()
        assertTrue(store.rows(SourceKind.JIRA).isEmpty())
        assertEquals(listOf("Finalizado"), store.state.value.sources.getValue(SourceKind.JIRA).done.map { it.status })
    }

    @Test
    fun reopeningAFinishedTaskBringsItBackToTheOpenList() = runTest {
        val src = OpenOnlySource(SourceKind.JIRA).apply { items[0] = items[0].copy(status = "Finalizado") }
        val store = TaskStore(this, { SourceKind.entries.associateWith { if (it == src.kind) src else ControlledSource(it, emptyList()) } })
        store.refreshDone(SourceKind.JIRA)
        advanceUntilIdle()
        val done = store.state.value.sources.getValue(SourceKind.JIRA).done.single()

        store.move(done, "En curso")
        advanceUntilIdle()
        assertEquals(listOf("En curso"), store.rows(SourceKind.JIRA).map { it.item.status })
        assertTrue(store.state.value.sources.getValue(SourceKind.JIRA).done.isEmpty())
    }

    @Test
    fun localSourcesListTheirFinishedTasksFromWhatTheyKeep() = runTest {
        val src = ControlledSource(SourceKind.PHONE, listOf("A", "B")).apply { items[1] = items[1].copy(status = "Finalizado") }
        assertEquals(listOf("B"), src.listDone().map { it.title })
    }

    @Test
    fun theDoneSearchFlipsTheNotDoneClauseOrNarrowsTheFilter() {
        assertEquals(
            "assignee = currentUser() AND statusCategory = Done ORDER BY updated DESC",
            doneJql("assignee = currentUser() AND statusCategory != Done ORDER BY updated DESC"),
        )
        assertEquals("(project = SCRUM) AND statusCategory = Done ORDER BY updated DESC", doneJql("project = SCRUM ORDER BY priority"))
        assertEquals("statusCategory = Done ORDER BY updated DESC", doneJql(""))
    }
}
