package dev.ossavemu.backlog.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RoutineBoardTest {
    /** In-memory hub; [gate] holds the next write open, [failNext] makes it fail. */
    private class FakeApi : RoutineApi {
        val rows = mutableListOf<Routine>()
        var gate: CompletableDeferred<Unit>? = null
        var failNext = false
        private var seq = 0

        private suspend fun write() {
            gate?.await()
            if (failNext) {
                failNext = false
                throw TaskSourceException("HTTP 503")
            }
        }

        override suspend fun list() = rows.toList()
        override suspend fun create(r: NewRoutine): Routine {
            write()
            return Routine("r${++seq}", r.name, r.schedule, r.prompt, r.enabled, "phone-app", seq.toLong(), seq.toLong(), 1).also { rows += it }
        }
        override suspend fun update(id: String, patch: RoutinePatch): Routine {
            write()
            val i = rows.indexOfFirst { it.id == id }
            return rows[i].copy(enabled = patch.enabled ?: rows[i].enabled, version = rows[i].version + 1).also { rows[i] = it }
        }
        override suspend fun session() = SessionInfo(42)
        override suspend fun delete(id: String) {
            write()
            rows.removeAll { it.id == id }
        }
    }

    private fun TestScope.board(api: FakeApi) = RoutineBoard(this, { api }, now = { 0 })

    @Test
    fun createShowsAtOnceThenTakesTheHubsId() = runTest {
        val api = FakeApi()
        val board = board(api)
        val gate = CompletableDeferred<Unit>()
        api.gate = gate
        board.create(NewRoutine("Resumen", "0 9 * * *", "Resume"))
        runCurrent()
        val temp = board.state.value.routines.single()
        assertTrue(temp.id in board.state.value.saving)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals("r1", board.state.value.routines.single().id)
        assertTrue(board.state.value.saving.isEmpty())
    }

    @Test
    fun aFailedToggleGoesBackAndSaysWhy() = runTest {
        val api = FakeApi()
        val board = board(api)
        board.create(NewRoutine("Resumen", "0 9 * * *", "Resume"))
        advanceUntilIdle()

        api.failNext = true
        board.setEnabled("r1", false)
        runCurrent()
        advanceUntilIdle()
        assertTrue(board.state.value.routines.single().enabled)
        assertTrue(assertNotNull(board.state.value.error).contains("Se revirtió"))
    }

    @Test
    fun aRefreshDuringAToggleKeepsTheOptimisticValue() = runTest {
        val api = FakeApi()
        val board = board(api)
        board.create(NewRoutine("Resumen", "0 9 * * *", "Resume"))
        advanceUntilIdle()

        val gate = CompletableDeferred<Unit>()
        api.gate = gate
        board.setEnabled("r1", false)
        runCurrent()
        board.refresh()
        assertFalse(board.state.value.routines.single().enabled)
        assertEquals(42, board.state.value.sessionSeenAt)

        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(board.state.value.routines.single().enabled)
        assertEquals(2, board.state.value.routines.single().version)
    }

    @Test
    fun aDeleteIsNotUndoneByARefreshAndIsRestoredOnFailure() = runTest {
        val api = FakeApi()
        val board = board(api)
        board.create(NewRoutine("A", "0 9 * * *", "a"))
        advanceUntilIdle()

        val gate = CompletableDeferred<Unit>()
        api.gate = gate
        api.failNext = true
        board.delete("r1")
        runCurrent()
        board.refresh()
        assertTrue(board.state.value.routines.isEmpty())

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals("r1", board.state.value.routines.single().id)
        assertTrue(assertNotNull(board.state.value.error).contains("Se restauró"))
    }
}
