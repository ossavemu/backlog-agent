package dev.ossavemu.backlog.server

import dev.ossavemu.backlog.core.CommandResult
import dev.ossavemu.backlog.core.CommandType
import dev.ossavemu.backlog.core.ImageBytes
import dev.ossavemu.backlog.core.LOCAL_STATUSES
import dev.ossavemu.backlog.core.NewTask
import dev.ossavemu.backlog.core.PhoneCommand
import dev.ossavemu.backlog.core.PhoneStatus
import dev.ossavemu.backlog.core.SourceKind
import dev.ossavemu.backlog.core.TaskAttachment
import dev.ossavemu.backlog.core.TaskItem
import dev.ossavemu.backlog.core.TaskSource
import dev.ossavemu.backlog.core.TaskSourceException
import dev.ossavemu.backlog.core.dbImageUrl
import dev.ossavemu.backlog.core.newTaskId
import dev.ossavemu.backlog.hub.HubDb
import dev.ossavemu.backlog.hub.Phone_mirror
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlin.time.Clock

/**
 * The phone's tasks as seen from the hub. Reads come from the last snapshot the phone uploaded;
 * writes are queued and applied by the phone on its next sync. The mirror is updated right away
 * so callers see the expected result before the phone confirms it.
 */
class PhoneRelaySource(
    private val db: HubDb,
    private val io: CoroutineDispatcher,
    private val requestedBy: String,
) : TaskSource {
    override val kind = SourceKind.PHONE
    private val q get() = db.hubQueries

    override suspend fun list(): List<TaskItem> = withContext(io) {
        val photos = q.photoAll().executeAsList().groupBy({ it.task_id }) {
            TaskAttachment(it.id, it.filename, it.mime, it.size, dbImageUrl(SourceKind.PHONE, it.id), dbImageUrl(SourceKind.PHONE, it.id, thumb = true), it.width?.toInt() ?: 0, it.height?.toInt() ?: 0)
        }
        q.mirrorAll().executeAsList().map { it.toItem().copy(attachments = photos[it.id].orEmpty()) }
    }

    /** The mirrored bytes of a phone photo. The thumbnail is the photo itself: the hub keeps one copy. */
    override suspend fun image(attachmentId: String, thumb: Boolean): ImageBytes = withContext(io) {
        q.photoData(attachmentId).executeAsOneOrNull()?.let { row -> row.data_?.let { ImageBytes(row.mime, it) } }
            ?: throw TaskSourceException("La foto $attachmentId aún no llega del celular: abre la app para que sincronice")
    }

    override suspend fun create(task: NewTask): TaskItem = withContext(io) {
        val title = task.title.trim()
        if (title.isEmpty()) throw TaskSourceException("El título no puede estar vacío")
        val id = newTaskId()
        db.transaction {
            q.enqueue(now(), CommandType.CREATE.name, id, title, task.description, null, task.dueAt, requestedBy)
            q.mirrorUpsert(id, title, task.description, LOCAL_STATUSES.first(), now(), task.dueAt)
        }
        q.mirrorById(id).executeAsOne().toItem()
    }

    override suspend fun statuses(id: String): List<String> = LOCAL_STATUSES

    override suspend fun setStatus(id: String, status: String): TaskItem = withContext(io) {
        if (status !in LOCAL_STATUSES) throw TaskSourceException("Estado desconocido: $status")
        val current = q.mirrorById(id).executeAsOneOrNull() ?: throw TaskSourceException("No existe la tarea $id en el celular")
        db.transaction {
            q.enqueue(now(), CommandType.SET_STATUS.name, id, null, null, status, null, requestedBy)
            q.mirrorUpsert(id, current.title, current.description, status, now(), current.due_at)
        }
        q.mirrorById(id).executeAsOne().toItem()
    }

    override suspend fun delete(id: String) = withContext(io) {
        q.mirrorById(id).executeAsOneOrNull() ?: throw TaskSourceException("No existe la tarea $id en el celular")
        db.transaction {
            q.enqueue(now(), CommandType.DELETE.name, id, null, null, null, null, requestedBy)
            q.mirrorDelete(id)
        }
    }

    companion object {
        private fun now() = Clock.System.now().toEpochMilliseconds()

        suspend fun pending(db: HubDb, io: CoroutineDispatcher): List<PhoneCommand> = withContext(io) {
            db.hubQueries.pending().executeAsList().map {
                PhoneCommand(it.id, CommandType.valueOf(it.type), it.task_id, it.title, it.description, it.status, it.due_at, it.requested_by)
            }
        }

        /**
         * Records the phone's results, replaces the mirror, then re-applies commands still pending.
         * Returns the ids of the snapshot's photos whose bytes the hub still lacks.
         */
        suspend fun acceptSync(db: HubDb, io: CoroutineDispatcher, results: List<CommandResult>, tasks: List<TaskItem>): List<String> =
            withContext(io) {
                val q = db.hubQueries
                db.transaction {
                    results.forEach { r -> q.complete(if (r.ok) "applied" else "failed", r.error, now(), r.id) }
                    q.mirrorClear()
                    tasks.forEach { q.mirrorUpsert(it.id, it.title, it.description, it.status, it.updatedAt, it.dueAt) }
                    q.pending().executeAsList().forEach { c ->
                        when (CommandType.valueOf(c.type)) {
                            CommandType.CREATE -> q.mirrorUpsert(c.task_id, c.title.orEmpty(), c.description.orEmpty(), LOCAL_STATUSES.first(), c.created_at, c.due_at)
                            CommandType.SET_STATUS -> q.mirrorById(c.task_id).executeAsOneOrNull()?.let {
                                q.mirrorUpsert(it.id, it.title, it.description, c.status.orEmpty(), c.created_at, it.due_at)
                            }
                            CommandType.DELETE -> q.mirrorDelete(c.task_id)
                        }
                    }
                    val photos = tasks.flatMap { t -> t.attachments.filter { it.isImage }.map { t.id to it } }
                    val keep = photos.map { it.second.id }.toSet()
                    q.photoIds().executeAsList().filterNot { it in keep }.forEach { q.photoDelete(it) }
                    photos.forEach { (task, a) -> q.photoMeta(a.id, task, a.filename, a.mimeType, a.size, a.width.toLong(), a.height.toLong()) }
                    q.stateSet("phone_last_sync_at", now().toString())
                }
                q.photoMissing().executeAsList()
            }

        /** Stores the bytes of a photo the snapshot announced; false when the hub does not expect it. */
        suspend fun storePhoto(db: HubDb, io: CoroutineDispatcher, id: String, mime: String, bytes: ByteArray): Boolean = withContext(io) {
            val q = db.hubQueries
            if (q.photoIds().executeAsList().none { it == id }) return@withContext false
            q.photoStore(bytes, mime, bytes.size.toLong(), id)
            true
        }

        suspend fun status(db: HubDb, io: CoroutineDispatcher): PhoneStatus = withContext(io) {
            val q = db.hubQueries
            PhoneStatus(
                lastSyncAt = q.stateGet("phone_last_sync_at").executeAsOneOrNull()?.toLongOrNull(),
                pendingCommands = q.pendingCount().executeAsOne().toInt(),
                mirroredTasks = q.mirrorCount().executeAsOne().toInt(),
            )
        }
    }

    private fun Phone_mirror.toItem() =
        TaskItem(id = id, title = title, description = description, status = status, source = SourceKind.PHONE, updatedAt = updated_at, dueAt = due_at)
}
