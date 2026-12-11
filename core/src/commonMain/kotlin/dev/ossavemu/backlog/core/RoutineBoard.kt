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

/** What the hub can do with routines; [RoutineClient] in the app, a fake in tests. */
interface RoutineApi {
    suspend fun list(): List<Routine>
    suspend fun create(r: NewRoutine): Routine
    suspend fun update(id: String, patch: RoutinePatch): Routine
    suspend fun delete(id: String)
    suspend fun session(): SessionInfo
}

data class RoutineBoardState(
    val routines: List<Routine> = emptyList(),
    /** Ids with a change in flight: the row shows it is saving. */
    val saving: Set<String> = emptySet(),
    /** Ids removed optimistically: a refresh must not bring them back before the hub confirms. */
    val deleting: Set<String> = emptySet(),
    val loaded: Boolean = false,
    /** Last check-in of the session's poller; null if it never checked in. */
    val sessionSeenAt: Long? = null,
    val error: String? = null,
)

/**
 * The routines as the app shows them, with optimistic edits: a change shows at once, the hub
 * confirms it, and a failure puts the last confirmed value back with the reason.
 */
class RoutineBoard(
    private val scope: CoroutineScope,
    private val api: () -> RoutineApi,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val _state = MutableStateFlow(RoutineBoardState())
    val state: StateFlow<RoutineBoardState> = _state.asStateFlow()
    private val refreshing = Mutex()
    private var tempSeq = 0

    suspend fun refresh() = refreshing.withLock {
        try {
            val fresh = api().list()
            val seen = api().session().lastSeenAt
            // Rows with a change in flight keep their optimistic value until the hub answers.
            _state.update { s ->
                val inFlight = s.routines.filter { it.id in s.saving }.associateBy { it.id }
                val merged = fresh.map { inFlight[it.id] ?: it } + inFlight.values.filter { r -> fresh.none { it.id == r.id } && r.id.startsWith(TEMP) }
                s.copy(routines = merged.filterNot { it.deleted || it.id in s.deleting }, loaded = true, sessionSeenAt = seen, error = null)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(loaded = true, error = e.message ?: e.toString()) }
        }
    }

    fun create(input: NewRoutine) {
        val temp = Routine(
            id = "$TEMP${++tempSeq}", name = input.name.trim(), schedule = input.schedule.trim(), prompt = input.prompt.trim(),
            enabled = input.enabled, createdBy = "phone-app", createdAt = now(), updatedAt = now(), version = 1,
        )
        _state.update { it.copy(routines = it.routines + temp, saving = it.saving + temp.id, error = null) }
        scope.launch {
            try {
                val saved = api().create(input)
                _state.update { s -> s.copy(routines = s.routines.map { if (it.id == temp.id) saved else it }, saving = s.saving - temp.id) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { s ->
                    s.copy(routines = s.routines.filterNot { it.id == temp.id }, saving = s.saving - temp.id, error = "No se creó «${temp.name}»: ${e.message}")
                }
            }
        }
    }

    fun setEnabled(id: String, enabled: Boolean) = change(id, { it.copy(enabled = enabled, version = it.version + 1) }) {
        api().update(id, RoutinePatch(enabled = enabled))
    }

    fun delete(id: String) {
        val before = _state.value.routines.firstOrNull { it.id == id } ?: return
        if (id in _state.value.saving) return
        _state.update { s -> s.copy(routines = s.routines.filterNot { it.id == id }, deleting = s.deleting + id, error = null) }
        scope.launch {
            try {
                api().delete(id)
                _state.update { s -> s.copy(deleting = s.deleting - id) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { s ->
                    val restored = (s.routines + before).sortedBy { it.createdAt }
                    s.copy(routines = restored, deleting = s.deleting - id, error = "Se restauró «${before.name}»: ${e.message}")
                }
            }
        }
    }

    private fun change(id: String, optimistic: (Routine) -> Routine, call: suspend () -> Routine) {
        val before = _state.value.routines.firstOrNull { it.id == id } ?: return
        if (id in _state.value.saving) return
        _state.update { s -> s.copy(routines = s.routines.map { if (it.id == id) optimistic(it) else it }, saving = s.saving + id, error = null) }
        scope.launch {
            try {
                val saved = call()
                _state.update { s -> s.copy(routines = s.routines.map { if (it.id == id) saved else it }, saving = s.saving - id) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { s ->
                    s.copy(routines = s.routines.map { if (it.id == id) before else it }, saving = s.saving - id, error = "Se revirtió «${before.name}»: ${e.message}")
                }
            }
        }
    }

    private companion object {
        const val TEMP = "tmp-routine-"
    }
}
