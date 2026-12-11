package dev.ossavemu.backlog.core

import dev.ossavemu.backlog.db.TaskDb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlin.time.Clock

@Serializable
data class AuditEntry(
    val id: Long,
    val at: Long,
    val actor: String,
    val source: String,
    val action: String,
    val target: String?,
    val detail: String?,
    val outcome: String,
    val error: String?,
)

/** Writes to the `audit` table of the database it is given. */
class AuditLog(
    private val db: TaskDb,
    private val actor: String,
    private val io: CoroutineDispatcher,
) {
    suspend fun record(
        source: String,
        action: String,
        target: String? = null,
        detail: String? = null,
        error: Throwable? = null,
    ) = withContext(io) {
        db.auditQueries.record(
            at = Clock.System.now().toEpochMilliseconds(),
            actor = actor,
            source = source,
            action = action,
            target = target,
            detail = detail?.take(500),
            outcome = if (error == null) "ok" else "error",
            error = error?.let { (it.message ?: it::class.simpleName ?: "error").take(500) },
        )
    }

    /** Same table, different actor (for example one per authenticated caller). */
    fun asActor(actor: String) = AuditLog(db, actor, io)

    suspend fun latest(limit: Long = 200): List<AuditEntry> = withContext(io) {
        db.auditQueries.latest(limit).executeAsList().map {
            AuditEntry(it.id, it.at, it.actor, it.source, it.action, it.target, it.detail, it.outcome, it.error)
        }
    }
}

/**
 * Records every call on [delegate] (reads included) in [audit], whether it succeeds or fails.
 * Errors are rethrown unchanged after being recorded.
 */
class AuditedTaskSource(
    private val delegate: TaskSource,
    private val audit: AuditLog,
) : TaskSource {
    override val kind get() = delegate.kind
    private val src get() = kind.name

    override suspend fun list(): List<TaskItem> =
        logged("list", detail = { "count=${it.size}" }) { delegate.list() }

    override suspend fun listDone(): List<TaskItem> =
        logged("list_done", detail = { "count=${it.size}" }) { delegate.listDone() }

    override suspend fun create(task: NewTask): TaskItem =
        logged("create", target = null, detail = { "id=${it.id} title=${it.title}" }) { delegate.create(task) }

    override suspend fun statuses(id: String): List<String> =
        logged("statuses", target = id, detail = { it.joinToString() }) { delegate.statuses(id) }

    override suspend fun setStatus(id: String, status: String): TaskItem =
        logged("set_status", target = id, detail = { "to=$status now=${it.status}" }, failDetail = "to=$status") {
            delegate.setStatus(id, status)
        }

    override suspend fun delete(id: String) =
        logged("delete", target = id, detail = { "deleted" }) { delegate.delete(id) }

    override val acceptsPhotos get() = delegate.acceptsPhotos

    override suspend fun attach(taskId: String, upload: ImageUpload): TaskAttachment =
        logged("attach", target = taskId, detail = { "id=${it.id} ${it.width}x${it.height} ${it.size}B" }, failDetail = "in=${upload.bytes.size}B") {
            delegate.attach(taskId, upload)
        }

    override suspend fun detach(taskId: String, attachmentId: String) =
        logged("detach", target = taskId, detail = { "id=$attachmentId" }) { delegate.detach(taskId, attachmentId) }

    /** Reads are not audited: a gallery would flood the log. */
    override suspend fun image(attachmentId: String, thumb: Boolean): ImageBytes = delegate.image(attachmentId, thumb)

    private suspend fun <T> logged(
        action: String,
        target: String? = null,
        detail: (T) -> String,
        failDetail: String? = null,
        block: suspend () -> T,
    ): T {
        val result = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            audit.record(src, action, target, failDetail, e)
            throw e
        }
        audit.record(src, action, target, detail(result))
        return result
    }
}

/** Records every change made to the session's routines; reads are left out (the poller would flood the log). */
class AuditedRoutineApi(private val delegate: RoutineApi, private val audit: AuditLog) : RoutineApi {
    override suspend fun list(): List<Routine> = delegate.list()

    override suspend fun session(): SessionInfo = delegate.session()

    override suspend fun create(r: NewRoutine): Routine =
        logged("routine_create", r.name, "schedule=${r.schedule}") { delegate.create(r) }.also { audit.record("HUB", "routine_create", it.id, "name=${r.name} schedule=${r.schedule}") }

    override suspend fun update(id: String, patch: RoutinePatch): Routine =
        logged("routine_update", id, patch.describe()) { delegate.update(id, patch) }.also { audit.record("HUB", "routine_update", id, patch.describe()) }

    override suspend fun delete(id: String) =
        logged("routine_delete", id, null) { delegate.delete(id) }.also { audit.record("HUB", "routine_delete", id) }

    /** Runs [block]; a failure is recorded with its error and rethrown. Success is recorded by the caller. */
    private suspend fun <T> logged(action: String, target: String?, detail: String?, block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        audit.record("HUB", action, target, detail, e)
        throw e
    }
}

private fun RoutinePatch.describe() = listOfNotNull(
    enabled?.let { if (it) "enabled" else "paused" },
    name?.let { "name=$it" },
    schedule?.let { "schedule=$it" },
    prompt?.let { "prompt changed" },
).joinToString(" ")

/** Where [MailChat] writes what happens in Correo. Message bodies are never recorded, only their shape. */
fun interface MailAudit {
    suspend fun record(action: String, target: String?, detail: String?, error: Throwable?)
}
