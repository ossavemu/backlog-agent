package dev.ossavemu.backlog.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock

data class AlarmBoardState(
    /** Soonest first. */
    val alarms: List<Alarm> = emptyList(),
    val loaded: Boolean = false,
    val error: String? = null,
    /** Ids removed optimistically; a refresh must not bring them back before the hub confirms. */
    val removing: Set<String> = emptySet(),
)

/**
 * The alarm queue as the app shows it. Removing one or clearing the queue is optimistic: rows go
 * at once, and come back with the reason if the hub refuses.
 */
class AlarmBoard(
    private val scope: CoroutineScope,
    private val api: () -> AlarmApi,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val _state = MutableStateFlow(AlarmBoardState())
    val state: StateFlow<AlarmBoardState> = _state.asStateFlow()
    private val refreshing = Mutex()

    suspend fun refresh() = refreshing.withLock {
        try {
            val fresh = api().list()
            _state.update { s -> s.copy(alarms = sorted(fresh.filterNot { it.id in s.removing }), loaded = true, error = null) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(loaded = true, error = e.message ?: e.toString()) }
        }
    }

    /** Creates through the hub (it computes the schedule), then shows the stored alarm. */
    suspend fun create(input: NewAlarm): Alarm? = try {
        api().create(input).also { saved -> _state.update { s -> s.copy(alarms = sorted(s.alarms + saved), error = null) } }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        _state.update { it.copy(error = "No se programó «${input.title}»: ${e.message}") }
        null
    }

    fun delete(id: String) {
        val before = _state.value.alarms.firstOrNull { it.id == id } ?: return
        _state.update { s -> s.copy(alarms = s.alarms - before, removing = s.removing + id, error = null) }
        scope.launch {
            try {
                api().delete(id)
                _state.update { s -> s.copy(removing = s.removing - id) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { s -> s.copy(alarms = sorted(s.alarms + before), removing = s.removing - id, error = "Se restauró «${before.title}»: ${e.message}") }
            }
        }
    }

    fun clear() {
        val before = _state.value.alarms
        if (before.isEmpty()) return
        val ids = before.map { it.id }.toSet()
        _state.update { s -> s.copy(alarms = emptyList(), removing = s.removing + ids, error = null) }
        scope.launch {
            try {
                api().clear()
                _state.update { s -> s.copy(removing = s.removing - ids) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { s -> s.copy(alarms = sorted(s.alarms + before), removing = s.removing - ids, error = "No se vació la cola: ${e.message}") }
            }
        }
    }

    /** The next moment an alarm goes off, from now on; null when it never will again. */
    fun nextOf(a: Alarm): Long? = a.upcoming.firstOrNull { it >= now() - GRACE_MILLIS }

    private fun sorted(list: List<Alarm>) = list.distinctBy { it.id }.sortedBy { nextOf(it) ?: Long.MAX_VALUE }

    companion object {
        /** An occurrence this late still fires (the phone may learn of a "now" alarm a moment after). */
        const val GRACE_MILLIS = 10 * 60 * 1000L
    }
}
