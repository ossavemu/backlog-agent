package dev.ossavemu.backlog.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock

data class FeedState(
    val reports: List<Report> = emptyList(),
    val error: String? = null,
    val checkedAt: Long? = null,
)

/**
 * The agents' progress reports as the phone sees them: newest first, fetched incrementally.
 *
 * [notifiedId] is a watermark kept on the device, so the foreground poller and the background
 * worker never notify the same report twice. The first poll on a fresh install only sets the
 * watermark: old history is shown in the feed but does not ring.
 */
class ReportFeed(
    private val fetch: suspend (after: Long, limit: Int) -> List<Report>,
    private val notifiedId: () -> Long?,
    private val setNotifiedId: (Long) -> Unit,
    private val keep: Int = 100,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val _state = MutableStateFlow(FeedState())
    val state: StateFlow<FeedState> = _state.asStateFlow()
    private val mutex = Mutex()

    /** Fetches what is new and returns the reports that nobody has been notified about yet. */
    suspend fun poll(): List<Report> = mutex.withLock {
        val known = _state.value.reports
        val fresh = try {
            fetch(known.firstOrNull()?.id ?: 0, PAGE)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(error = e.message ?: e.toString(), checkedAt = now()) }
            return emptyList()
        }
        val merged = (fresh + known).distinctBy { it.id }.sortedByDescending { it.id }.take(keep)
        _state.value = FeedState(merged, error = null, checkedAt = now())

        val mark = notifiedId()
        val top = merged.firstOrNull()?.id ?: 0
        if (mark == null) {
            // Fresh install: everything already there is history; from here on, new reports ring.
            setNotifiedId(top)
            return emptyList()
        }
        if (top > mark) setNotifiedId(top)
        return fresh.filter { it.id > mark }.sortedBy { it.id }
    }

    /**
     * Runs [remote] (the hub delete) and empties the feed, holding the poll lock so a poll in
     * flight cannot bring the old reports back. On failure the feed stays as it was.
     */
    suspend fun clear(remote: suspend () -> Unit) = mutex.withLock {
        remote()
        _state.value = FeedState(checkedAt = now())
    }

    private companion object {
        const val PAGE = 50
    }
}
