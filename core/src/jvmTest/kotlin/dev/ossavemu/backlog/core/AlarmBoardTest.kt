package dev.ossavemu.backlog.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AlarmBoardTest {
    private class FakeApi(var clock: Long = 1_000_000) : AlarmApi {
        val rows = mutableListOf<Alarm>()
        var gate: CompletableDeferred<Unit>? = null
        var fail = false
        private var seq = 0
        private suspend fun write() {
            gate?.await()
            if (fail) throw TaskSourceException("HTTP 503")
        }
        override suspend fun list() = rows.toList()
        override suspend fun create(a: NewAlarm): Alarm {
            write()
            val at = a.inSeconds?.let { clock + it * 1000 } ?: a.at
            return Alarm("a${++seq}", a.title, a.body, at, a.schedule, a.ring, "phone-app", clock, upcoming = listOfNotNull(at)).also { rows += it }
        }
        override suspend fun delete(id: String) {
            write()
            rows.removeAll { it.id == id }
        }
        override suspend fun clear(): Int {
            write()
            return rows.size.also { rows.clear() }
        }
    }

    private fun TestScope.board(api: FakeApi) = AlarmBoard(this, { api }, now = { api.clock })

    @Test
    fun soonestFirst() = runTest {
        val api = FakeApi()
        val board = board(api)
        board.create(NewAlarm("tarde", inSeconds = 600))
        board.create(NewAlarm("pronto", inSeconds = 5))
        assertEquals(listOf("pronto", "tarde"), board.state.value.alarms.map { it.title })
    }

    @Test
    fun clearingEmptiesAtOnceAndRestoresIfTheHubRefuses() = runTest {
        val api = FakeApi()
        val board = board(api)
        board.create(NewAlarm("a", inSeconds = 5))
        board.create(NewAlarm("b", inSeconds = 9))
        val gate = CompletableDeferred<Unit>()
        api.gate = gate
        api.fail = true
        board.clear()
        runCurrent()
        assertTrue(board.state.value.alarms.isEmpty())
        board.refresh()
        assertTrue(board.state.value.alarms.isEmpty(), "a refresh must not undo the optimistic clear")

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("a", "b"), board.state.value.alarms.map { it.title })
        assertTrue(assertNotNull(board.state.value.error).contains("No se vació"))
    }

    @Test
    fun deleteGoesAtOnce() = runTest {
        val api = FakeApi()
        val board = board(api)
        val a = assertNotNull(board.create(NewAlarm("a", inSeconds = 5)))
        board.delete(a.id)
        advanceUntilIdle()
        assertTrue(board.state.value.alarms.isEmpty())
        assertTrue(api.rows.isEmpty())
    }

    @Test
    fun aPastOccurrenceStillCountsForTenMinutesThenNot() = runTest {
        val api = FakeApi()
        val board = board(api)
        val a = Alarm("x", "x", at = api.clock - 60_000, createdBy = "agent", createdAt = 0, upcoming = listOf(api.clock - 60_000))
        assertEquals(a.at, board.nextOf(a))
        api.clock += AlarmBoard.GRACE_MILLIS
        assertNull(board.nextOf(a))
    }
}
