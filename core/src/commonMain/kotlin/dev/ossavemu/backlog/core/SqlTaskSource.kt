package dev.ossavemu.backlog.core

import dev.ossavemu.backlog.db.Task
import dev.ossavemu.backlog.db.TaskDb
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.uuid.Uuid

/** Local statuses for the SQLite-backed sources (phone and Mac); the last one matches Jira's. */
val LOCAL_STATUSES = listOf("Por hacer", "En curso", "Finalizado")

/** Older names still accepted from callers (Claude, queued phone commands). */
private val LEGACY_STATUSES = mapOf("Hecho" to "Finalizado")

/**
 * A task repository backed by SQLite. The phone uses it directly; the Mac
 * server uses it behind HTTP. [seed] runs once, on an empty database.
 */
class SqlTaskSource(
    private val db: TaskDb,
    override val kind: SourceKind,
    private val io: CoroutineDispatcher,
    seed: List<NewTask> = emptyList(),
    /** Compiles photos before they are stored; null leaves this database without photos. */
    private val compiler: ImageCompiler? = null,
) : TaskSource {

    init {
        val q = db.taskQueries
        if (q.countAll().executeAsOne() == 0L) {
            db.transaction { seed.forEach { insert(it) } }
        }
    }

    override suspend fun list(): List<TaskItem> = withContext(io) {
        val byTask = db.taskQueries.attachmentsMeta().executeAsList().groupBy({ it.task_id }) {
            TaskAttachment(
                id = it.id, filename = it.filename, mimeType = it.mime, size = it.size,
                url = dbImageUrl(kind, it.id), thumbnailUrl = dbImageUrl(kind, it.id, thumb = true),
                width = it.width.toInt(), height = it.height.toInt(),
            )
        }
        db.taskQueries.selectAll().executeAsList().map { it.toItem(byTask[it.id].orEmpty()) }
    }

    override val acceptsPhotos get() = compiler != null

    override suspend fun attach(taskId: String, upload: ImageUpload): TaskAttachment {
        val c = compiler ?: throw TaskSourceException("${kind.label} no guarda fotos")
        if (upload.bytes.size > ImageSpec.MAX_UPLOAD_BYTES) throw TaskSourceException("La foto pesa más de 25 MB")
        withContext(io) { db.taskQueries.selectById(taskId).executeAsOneOrNull() } ?: throw TaskSourceException("No existe la tarea $taskId")
        val img = c.compile(upload)
        return withContext(io) {
            val id = newTaskId()
            db.transaction {
                db.taskQueries.attachmentInsert(
                    id, taskId, img.filename, img.mime, img.width.toLong(), img.height.toLong(), img.data.size.toLong(),
                    img.data, img.thumb, img.thumbMime, now(),
                )
                db.taskQueries.touch(now(), taskId)
            }
            TaskAttachment(
                id = id, filename = img.filename, mimeType = img.mime, size = img.data.size.toLong(),
                url = dbImageUrl(kind, id), thumbnailUrl = dbImageUrl(kind, id, thumb = true), width = img.width, height = img.height,
            )
        }
    }

    override suspend fun detach(taskId: String, attachmentId: String) = withContext(io) {
        db.transaction {
            db.taskQueries.attachmentDelete(attachmentId, taskId)
            db.taskQueries.touch(now(), taskId)
        }
    }

    override suspend fun image(attachmentId: String, thumb: Boolean): ImageBytes = withContext(io) {
        if (thumb) {
            db.taskQueries.attachmentThumb(attachmentId).executeAsOneOrNull()?.let { ImageBytes(it.thumb_mime, it.thumb) }
        } else {
            db.taskQueries.attachmentData(attachmentId).executeAsOneOrNull()?.let { ImageBytes(it.mime, it.data_) }
        } ?: throw TaskSourceException("No existe la foto $attachmentId")
    }

    override suspend fun create(task: NewTask): TaskItem = withContext(io) {
        val title = task.title.trim()
        if (title.isEmpty()) throw TaskSourceException("El título no puede estar vacío")
        insert(task.copy(title = title))
    }

    /** Creates with a fixed id; returns the existing task if that id is already there (idempotent). */
    suspend fun createWithId(id: String, task: NewTask): TaskItem = withContext(io) {
        val title = task.title.trim()
        if (title.isEmpty()) throw TaskSourceException("El título no puede estar vacío")
        db.taskQueries.selectById(id).executeAsOneOrNull()?.toItem() ?: run {
            db.taskQueries.insert(id, title, task.description, LOCAL_STATUSES.first(), now(), task.dueAt)
            db.taskQueries.selectById(id).executeAsOne().toItem()
        }
    }

    override suspend fun statuses(id: String): List<String> = LOCAL_STATUSES

    override suspend fun setStatus(id: String, status: String): TaskItem = withContext(io) {
        val target = LEGACY_STATUSES[status] ?: status
        if (target !in LOCAL_STATUSES) throw TaskSourceException("Estado desconocido: $status")
        db.taskQueries.updateStatus(target, now(), id)
        db.taskQueries.selectById(id).executeAsOneOrNull()?.toItem()
            ?: throw TaskSourceException("No existe la tarea $id")
    }

    override suspend fun delete(id: String) = withContext(io) {
        db.transaction {
            db.taskQueries.selectById(id).executeAsOneOrNull()
                ?: throw TaskSourceException("No existe la tarea $id")
            db.taskQueries.attachmentDeleteForTask(id)
            db.taskQueries.deleteById(id)
        }
    }

    private fun insert(task: NewTask): TaskItem {
        val id = newTaskId()
        db.taskQueries.insert(id, task.title, task.description, LOCAL_STATUSES.first(), now(), task.dueAt)
        return db.taskQueries.selectById(id).executeAsOne().toItem()
    }

    private fun now(): Long = Clock.System.now().toEpochMilliseconds()

    private fun Task.toItem(attachments: List<TaskAttachment> = emptyList()) = TaskItem(
        id = id,
        title = title,
        description = description,
        status = status,
        source = kind,
        updatedAt = updated_at,
        dueAt = due_at,
        attachments = attachments,
    )
}

fun newTaskId(): String = Uuid.random().toString()
