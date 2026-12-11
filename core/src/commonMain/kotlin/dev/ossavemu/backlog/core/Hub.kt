package dev.ossavemu.backlog.core

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.plugins.timeout
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.serialization.Serializable
import kotlin.coroutines.cancellation.CancellationException

/*
 * The Mac server is the hub: one authenticated API in front of the three task repositories.
 * The phone has no server, so the hub keeps a mirror of the phone's tasks plus a queue of
 * commands; the phone applies the queue and uploads a fresh snapshot each time it syncs.
 */

@Serializable
enum class CommandType { CREATE, SET_STATUS, DELETE }

@Serializable
data class PhoneCommand(
    val id: Long,
    val type: CommandType,
    val taskId: String,
    val title: String? = null,
    val description: String? = null,
    val status: String? = null,
    val dueAt: Long? = null,
    val requestedBy: String,
)

@Serializable
data class CommandResult(val id: Long, val ok: Boolean, val error: String? = null)

@Serializable
data class PhoneSyncRequest(val results: List<CommandResult>, val tasks: List<TaskItem>)

/** Photos of the snapshot whose bytes the hub lacks; the phone uploads each with PUT /v1/phone/photos/{id}. */
@Serializable
data class PhoneSyncResponse(val missingPhotos: List<String> = emptyList())

@Serializable
data class PhoneStatus(val lastSyncAt: Long?, val pendingCommands: Int, val mirroredTasks: Int)

@Serializable
data class SourceInfo(val kind: SourceKind, val label: String, val available: Boolean, val note: String)

/** What an agent says about its own work: where it is, what it finished, what stops it. */
@Serializable
enum class ReportKind { PROGRESS, DONE, BLOCKED, QUESTION }

/** Body of POST /v1/reports. [source] and [taskId] point at the task the report is about, when there is one. */
@Serializable
data class ReportInput(
    val kind: ReportKind = ReportKind.PROGRESS,
    val title: String,
    val body: String = "",
    val source: String? = null,
    val taskId: String? = null,
)

@Serializable
data class Report(
    val id: Long,
    val at: Long,
    val author: String,
    val kind: ReportKind,
    val title: String,
    val body: String,
    val source: String? = null,
    val taskId: String? = null,
)

const val REPORT_TITLE_MAX = 200
const val REPORT_BODY_MAX = 8_000

/** Phone side of the sync: pulls queued commands, applies them locally, uploads a snapshot. */
class PhoneSync(
    private val http: HttpClient,
    private val config: MacConfig,
    private val local: SqlTaskSource,
    private val audit: AuditLog,
) {
    private val base = config.baseUrl.trimEnd('/')

    /** Returns how many queued commands were applied. */
    suspend fun sync(): Int {
        if (!config.isComplete) return 0
        val commands: List<PhoneCommand> = http.get("$base/v1/phone/commands") { bearerAuth(config.token) }
            .ensureOk("Leer comandos del hub").body()
        val results = commands.map { apply(it) }
        val missing = http.post("$base/v1/phone/sync") {
            bearerAuth(config.token)
            contentType(ContentType.Application.Json)
            setBody(PhoneSyncRequest(results, local.list()))
        }.ensureOk("Sincronizar con el hub").let { res ->
            // An older hub answers 204 and mirrors no photos.
            if (res.status == HttpStatusCode.NoContent) emptyList() else res.body<PhoneSyncResponse>().missingPhotos
        }
        val mirrored = missing.count { mirrorPhoto(it) }
        audit.record("PHONE", "sync", detail = "applied=${results.count { it.ok }} failed=${results.count { !it.ok }} photos=$mirrored/${missing.size}")
        return results.count { it.ok }
    }

    /** Sends one photo's bytes so agents on the Mac can look at it; a failure waits for the next sync. */
    private suspend fun mirrorPhoto(id: String): Boolean = try {
        val img = local.image(id, thumb = false)
        http.put("$base/v1/phone/photos/$id") {
            bearerAuth(config.token)
            contentType(ContentType.parse(img.mime))
            setBody(img.bytes)
            timeout { requestTimeoutMillis = UPLOAD_TIMEOUT_MILLIS }
        }.ensureOk("Subir la foto $id al hub")
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        audit.record("PHONE", "photo_mirror", id, error = e)
        false
    }

    private suspend fun apply(c: PhoneCommand): CommandResult {
        val log = audit.asActor("${c.requestedBy}-via-hub")
        val action = c.type.name.lowercase()
        return try {
            when (c.type) {
                CommandType.CREATE -> local.createWithId(c.taskId, NewTask(c.title.orEmpty(), c.description.orEmpty(), c.dueAt))
                CommandType.SET_STATUS -> local.setStatus(c.taskId, c.status.orEmpty())
                CommandType.DELETE -> local.delete(c.taskId)
            }
            log.record("PHONE", action, c.taskId, "hub command ${c.id}")
            CommandResult(c.id, ok = true)
        } catch (e: TaskSourceException) {
            log.record("PHONE", action, c.taskId, "hub command ${c.id}", e)
            CommandResult(c.id, ok = false, error = e.message)
        }
    }
}

/**
 * The hub's tunnel, as the phone learns it on the home Wi-Fi (never through the tunnel itself):
 * its address, the remote key, and when pairing was last offered from the computer.
 */
@Serializable
data class RemoteInfo(val url: String, val key: String, val offeredAt: Long? = null) {
    override fun toString() = "RemoteInfo($url, key=***, offeredAt=$offeredAt)"
}

/** Read-only view of the hub for status screens. */
class HubClient(private val http: HttpClient, private val config: MacConfig) {
    private val base = config.baseUrl.trimEnd('/')

    suspend fun sources(): List<SourceInfo> {
        if (!config.isComplete) throw TaskSourceException("Falta el token del celular en Ajustes, o el Mac no está en tu Wi-Fi")
        return http.get("$base/v1/sources") { bearerAuth(config.token) }.ensureOk("Leer el hub").body()
    }

    /** The tunnel's address and key; null when the hub has no tunnel up. Only answered on the home network. */
    suspend fun remote(): RemoteInfo? {
        if (!config.isComplete) throw TaskSourceException("Falta el token del celular en Ajustes, o el Mac no está en tu Wi-Fi")
        val response = http.get("$base/v1/remote") { bearerAuth(config.token) }
        if (response.status == HttpStatusCode.NotFound) return null
        return response.ensureOk("Leer el túnel").body()
    }

    /** Marks the pairing offer as handled (accepted or declined). */
    suspend fun clearRemoteOffer() {
        if (!config.isComplete) throw TaskSourceException("Falta el token del celular en Ajustes, o el Mac no está en tu Wi-Fi")
        http.delete("$base/v1/remote/offer") { bearerAuth(config.token) }.ensureOk("Cerrar la oferta del túnel")
    }

    /** Deletes every report in the hub (all devices see an empty feed). */
    suspend fun clearReports() {
        if (!config.isComplete) throw TaskSourceException("Falta el token del celular en Ajustes, o el Mac no está en tu Wi-Fi")
        http.delete("$base/v1/reports") { bearerAuth(config.token) }.ensureOk("Borrar los avances")
    }

    /** Reports with an id above [after], newest first. */
    suspend fun reports(after: Long = 0, limit: Int = 50): List<Report> {
        if (!config.isComplete) throw TaskSourceException("Falta el token del celular en Ajustes, o el Mac no está en tu Wi-Fi")
        return http.get("$base/v1/reports") {
            bearerAuth(config.token)
            parameter("after", after)
            parameter("limit", limit)
        }.ensureOk("Leer los avances").body()
    }
}
