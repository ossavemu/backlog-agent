package dev.ossavemu.backlog.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.Clock

/** Where a task sits in the flow, whatever its source calls the status. Drives the status rail. */
/** Where a status sits in the flow. Review is its own step: work is done but waits on someone else. */
enum class Stage { TODO, DOING, REVIEW, DONE }

fun stageOf(status: String): Stage {
    val s = status.lowercase()
    return when {
        listOf("hecho", "finaliz", "done", "cerrad", "resuelt", "complet").any { it in s } -> Stage.DONE
        listOf("revisi", "review", "qa", "prueba", "test", "valida").any { it in s } -> Stage.REVIEW
        listOf("curso", "progres", "bloque", "doing").any { it in s } -> Stage.DOING
        else -> Stage.TODO
    }
}

const val DAY_MILLIS: Long = 86_400_000L

/** Whole days from [now] until [due] (negative = overdue); the time of day is rounded away. */
fun dueInDays(due: Long, now: Long): Long {
    val diff = due - now
    return if (diff >= 0) (diff + DAY_MILLIS - 1) / DAY_MILLIS else -((-diff) / DAY_MILLIS)
}

/** Case-insensitive text search over everything a person would type: title, notes, status, ref and comments. */
fun TaskItem.matchesQuery(query: String): Boolean {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return true
    return listOf(id, title, description, status).any { it.lowercase().contains(q) } ||
        comments.any { it.body.lowercase().contains(q) || it.author.lowercase().contains(q) } ||
        fields.any { it.value.lowercase().contains(q) || it.label.lowercase().contains(q) }
}

/** Open tasks due within [withinDays] from [now] (overdue included), due date first. */
fun dueSoon(items: List<TaskItem>, now: Long, withinDays: Long = 7): List<TaskItem> =
    items.filter { item ->
        val due = item.dueAt
        due != null && stageOf(item.status) != Stage.DONE && dueInDays(due, now) <= withinDays
    }.sortedBy { it.dueAt }

/** Work started but not touched for [olderThanDays]: "doing/review" with an old [TaskItem.updatedAt]. */
fun staleInProgress(items: List<TaskItem>, now: Long, olderThanDays: Long = 7): List<TaskItem> =
    items.filter { item ->
        val stage = stageOf(item.status)
        (stage == Stage.DOING || stage == Stage.REVIEW) &&
            item.updatedAt in 1 until (now - olderThanDays * DAY_MILLIS)
    }.sortedBy { it.updatedAt }

/** What is in flight for a row. The row already shows the expected result. */
enum class Pending { CREATING, MOVING, DELETING }

data class TaskRow(val item: TaskItem, val pending: Pending? = null)

data class SourceState(
    val rows: List<TaskRow> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val loadedAt: Long? = null,
    /** Finished tasks, loaded on demand for the Finalizadas view; newest first. */
    val done: List<TaskItem> = emptyList(),
    val doneLoading: Boolean = false,
    val doneError: String? = null,
)

data class Notice(val id: Long, val message: String, val isError: Boolean, val canUndo: Boolean = false)

data class StoreState(
    val sources: Map<SourceKind, SourceState> = SourceKind.entries.associateWith { SourceState() },
    val notice: Notice? = null,
)

/**
 * Optimistic task state for the UI.
 *
 * Every mutation updates [state] first and calls the source afterwards. On failure the previous
 * value is restored and a notice explains what was rolled back. Local deletes are deferred for
 * [undoWindowMillis] so they can be undone; Jira deletes are committed at once (the UI confirms
 * them first). A refresh never overwrites rows with an operation still in flight.
 */
class TaskStore(
    private val scope: CoroutineScope,
    private val sources: () -> Map<SourceKind, TaskSource>,
    private val beforeRefresh: suspend (SourceKind) -> Unit = {},
    private val undoWindowMillis: Long = 5_000,
) {
    private val _state = MutableStateFlow(StoreState())
    val state: StateFlow<StoreState> = _state.asStateFlow()

    /** Task id -> optimistic row (null item = optimistically deleted). */
    private val overlay = mutableMapOf<String, TaskRow?>()
    private var pendingDelete: Triple<TaskItem, Int, Job>? = null
    private var tempSeq = 0
    private var noticeSeq = 0L

    fun refreshAll() = SourceKind.entries.forEach { refresh(it) }

    fun refresh(kind: SourceKind) {
        setSource(kind) { it.copy(loading = true) }
        scope.launch {
            runCatching {
                beforeRefresh(kind)
                source(kind).list()
            }.onSuccess { items ->
                setSource(kind) { it.copy(rows = withOverlay(kind, items), loading = false, error = null, loadedAt = now()) }
            }.onFailure { e ->
                setSource(kind) { it.copy(loading = false, error = e.message ?: e.toString()) }
            }
        }
    }

    /** Loads the finished tasks of [kind] for the Finalizadas view. */
    fun refreshDone(kind: SourceKind) {
        setSource(kind) { it.copy(doneLoading = true) }
        scope.launch {
            runCatching {
                beforeRefresh(kind)
                source(kind).listDone()
            }.onSuccess { items ->
                setSource(kind) { it.copy(done = items, doneLoading = false, doneError = null) }
            }.onFailure { e ->
                setSource(kind) { it.copy(doneLoading = false, doneError = e.message ?: e.toString()) }
            }
        }
    }

    fun create(kind: SourceKind, task: NewTask) {
        val temp = TaskItem(
            id = "tmp-${++tempSeq}",
            title = task.title.trim(),
            description = task.description,
            status = if (kind == SourceKind.JIRA) "Por hacer" else LOCAL_STATUSES.first(),
            source = kind,
            dueAt = task.dueAt,
            updatedAt = now(),
        )
        setRows(kind) { listOf(TaskRow(temp, Pending.CREATING)) + it }
        scope.launch {
            runCatching { source(kind).create(task) }
                .onSuccess { real -> setRows(kind) { rows -> rows.map { if (it.item.id == temp.id) TaskRow(real) else it } } }
                .onFailure { e ->
                    setRows(kind) { rows -> rows.filterNot { it.item.id == temp.id } }
                    notify("No se pudo crear «${temp.title}»: ${e.message}", isError = true)
                }
        }
    }

    fun move(item: TaskItem, status: String) {
        if (status == item.status) return
        val before = rowOf(item) ?: TaskRow(item)
        // Moving counts as a modification: the task jumps to the top of recency-ordered lists.
        val optimistic = TaskRow(item.copy(status = status, updatedAt = now()), Pending.MOVING)
        overlay[item.id] = optimistic
        replaceRow(item.source, item.id) { optimistic }
        scope.launch {
            runCatching { source(item.source).setStatus(item.id, status) }
                .onSuccess { real ->
                    overlay.remove(item.id)
                    // Keep both lists true to the source: a finished task joins Finalizadas at the
                    // top, and one reopened from Finalizadas comes back to the open list.
                    val finished = stageOf(real.status) == Stage.DONE
                    setSource(item.source) { s ->
                        val rows = if (s.rows.any { it.item.id == item.id }) {
                            s.rows.map { if (it.item.id == item.id) TaskRow(real) else it }
                        } else if (!finished) {
                            listOf(TaskRow(real)) + s.rows
                        } else {
                            s.rows
                        }
                        s.copy(rows = rows, done = (if (finished) listOf(real) else emptyList()) + s.done.filterNot { it.id == item.id })
                    }
                }
                .onFailure { e ->
                    overlay.remove(item.id)
                    replaceRow(item.source, item.id) { before.copy(pending = null) }
                    notify("No se pudo mover «${item.title}» a $status. Se revirtió: ${e.message}", isError = true)
                }
        }
    }

    /** Moves to the closest status that is further along the flow. Returns false if there is none. */
    suspend fun advance(item: TaskItem): Boolean {
        val current = stageOf(item.status)
        val options = runCatching { source(item.source).statuses(item.id) }.getOrElse {
            notify("No se pudieron leer los estados de «${item.title}»: ${it.message}", isError = true)
            return false
        }
        val next = options.filter { stageOf(it) > current }.minByOrNull { stageOf(it) } ?: return false
        move(item, next)
        return true
    }

    suspend fun statuses(item: TaskItem): List<String> = source(item.source).statuses(item.id)

    fun delete(item: TaskItem) {
        commitPendingDelete()
        val kind = item.source
        val index = rowsOf(kind).indexOfFirst { it.item.id == item.id }
        overlay[item.id] = null
        setRows(kind) { rows -> rows.filterNot { it.item.id == item.id } }

        if (kind == SourceKind.JIRA) {
            scope.launch { commitDelete(item, index) }
            return
        }
        val job = scope.launch {
            delay(undoWindowMillis)
            pendingDelete = null
            commitDelete(item, index)
        }
        pendingDelete = Triple(item, index, job)
        notify("Eliminaste «${item.title}»", isError = false, canUndo = true)
    }

    fun undo() {
        val (item, index, job) = pendingDelete ?: return
        job.cancel()
        pendingDelete = null
        overlay.remove(item.id)
        restore(item, index)
        dismissNotice()
    }

    fun dismissNotice() = _state.update { it.copy(notice = null) }

    /** Runs a pending local delete now (for example when the app goes to the background). */
    fun commitPendingDelete() {
        val (item, index, job) = pendingDelete ?: return
        job.cancel()
        pendingDelete = null
        scope.launch { commitDelete(item, index) }
    }

    private suspend fun commitDelete(item: TaskItem, index: Int) {
        runCatching { source(item.source).delete(item.id) }
            .onSuccess { overlay.remove(item.id) }
            .onFailure { e ->
                overlay.remove(item.id)
                restore(item, index)
                notify("No se pudo eliminar «${item.title}». Se restauró: ${e.message}", isError = true)
            }
    }

    private fun restore(item: TaskItem, index: Int) = setRows(item.source) { rows ->
        if (rows.any { it.item.id == item.id }) rows
        else rows.toMutableList().apply { add(index.coerceIn(0, size), TaskRow(item)) }
    }

    /** Fresh rows from the source, with in-flight changes laid on top and pending creates kept first. */
    private fun withOverlay(kind: SourceKind, items: List<TaskItem>): List<TaskRow> {
        val rows = items.mapNotNull { item -> if (item.id in overlay) overlay[item.id] else TaskRow(item) }
        val creating = rowsOf(kind).filter { it.pending == Pending.CREATING }
        return creating + rows
    }

    private fun source(kind: SourceKind) = sources().getValue(kind)
    private fun rowsOf(kind: SourceKind) = _state.value.sources.getValue(kind).rows
    private fun rowOf(item: TaskItem) = rowsOf(item.source).firstOrNull { it.item.id == item.id }

    private fun setSource(kind: SourceKind, f: (SourceState) -> SourceState) =
        _state.update { s -> s.copy(sources = s.sources + (kind to f(s.sources.getValue(kind)))) }

    private fun setRows(kind: SourceKind, f: (List<TaskRow>) -> List<TaskRow>) = setSource(kind) { it.copy(rows = f(it.rows)) }

    private fun replaceRow(kind: SourceKind, id: String, f: (TaskRow) -> TaskRow) =
        setRows(kind) { rows -> rows.map { if (it.item.id == id) f(it) else it } }

    private fun notify(message: String, isError: Boolean, canUndo: Boolean = false) =
        _state.update { it.copy(notice = Notice(++noticeSeq, message, isError, canUndo)) }

    private fun now() = Clock.System.now().toEpochMilliseconds()
}
