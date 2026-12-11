package dev.ossavemu.backlog.core

import dev.ossavemu.backlog.db.Task
import dev.ossavemu.backlog.db.TaskDb
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.uuid.Uuid

/** Local statuses for the SQLite-backed sources (phone and Mac). */
val LOCAL_STATUSES = listOf("Por hacer", "En curso", "Hecho")

/**
 * A task repository backed by SQLite. The phone uses it directly; the Mac
 * server uses it behind HTTP. [seed] runs once, on an empty database.
 */
class SqlTaskSource(
    private val db: TaskDb,
    override val kind: SourceKind,
    private val io: CoroutineDispatcher,
    seed: List<NewTask> = emptyList(),
) : TaskSource {

    init {
        val q = db.taskQueries
        if (q.countAll().executeAsOne() == 0L) {
            db.transaction { seed.forEach { insert(it) } }
        }
    }

    override suspend fun list(): List<TaskItem> = withContext(io) {
        db.taskQueries.selectAll().executeAsList().map { it.toItem() }
    }

    override suspend fun create(task: NewTask): TaskItem = withContext(io) {
        val title = task.title.trim()
        if (title.isEmpty()) throw TaskSourceException("El título no puede estar vacío")
        insert(task.copy(title = title))
    }

    override suspend fun statuses(id: String): List<String> = LOCAL_STATUSES

    override suspend fun setStatus(id: String, status: String): TaskItem = withContext(io) {
        if (status !in LOCAL_STATUSES) throw TaskSourceException("Estado desconocido: $status")
        db.taskQueries.updateStatus(status, now(), id)
        db.taskQueries.selectById(id).executeAsOneOrNull()?.toItem()
            ?: throw TaskSourceException("No existe la tarea $id")
    }

    override suspend fun delete(id: String) = withContext(io) {
        db.transaction {
            db.taskQueries.selectById(id).executeAsOneOrNull()
                ?: throw TaskSourceException("No existe la tarea $id")
            db.taskQueries.deleteById(id)
        }
    }

    private fun insert(task: NewTask): TaskItem {
        val id = Uuid.random().toString()
        db.taskQueries.insert(id, task.title, task.description, LOCAL_STATUSES.first(), now())
        return db.taskQueries.selectById(id).executeAsOne().toItem()
    }

    private fun now(): Long = Clock.System.now().toEpochMilliseconds()

    private fun Task.toItem() = TaskItem(
        id = id,
        title = title,
        description = description,
        status = status,
        source = kind,
        updatedAt = updated_at,
    )
}
