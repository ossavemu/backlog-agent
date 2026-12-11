package dev.ossavemu.backlog.server

import io.ktor.server.response.respondBytes
import io.ktor.server.response.header
import io.ktor.server.request.contentType
import io.ktor.server.request.contentLength
import io.ktor.http.decodeURLQueryComponent
import io.ktor.http.HttpHeaders
import io.ktor.http.ContentType
import dev.ossavemu.backlog.core.toDto
import dev.ossavemu.backlog.core.ImageUpload
import dev.ossavemu.backlog.core.ImageSpec
import dev.ossavemu.backlog.core.ImageCompiler
import dev.ossavemu.backlog.core.FILENAME_HEADER
import dev.ossavemu.backlog.core.AppJson
import dev.ossavemu.backlog.core.AuditLog
import dev.ossavemu.backlog.core.AuditedTaskSource
import dev.ossavemu.backlog.core.MailSecrets
import dev.ossavemu.backlog.core.NewTask
import dev.ossavemu.backlog.core.PhoneSyncRequest
import dev.ossavemu.backlog.core.PhoneSyncResponse
import dev.ossavemu.backlog.core.REPORT_BODY_MAX
import dev.ossavemu.backlog.core.REPORT_TITLE_MAX
import dev.ossavemu.backlog.core.Report
import dev.ossavemu.backlog.core.ReportInput
import dev.ossavemu.backlog.core.ReportKind
import dev.ossavemu.backlog.core.SessionInfo
import dev.ossavemu.backlog.core.SourceInfo
import dev.ossavemu.backlog.core.SourceKind
import dev.ossavemu.backlog.core.StatusChange
import dev.ossavemu.backlog.core.TaskItem
import dev.ossavemu.backlog.core.TaskRef
import dev.ossavemu.backlog.core.TaskSource
import dev.ossavemu.backlog.core.ref
import dev.ossavemu.backlog.core.TaskSourceException
import dev.ossavemu.backlog.hub.HubDb
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import dev.ossavemu.backlog.core.RemoteInfo
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.UserIdPrincipal
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.bearer
import io.ktor.server.auth.principal
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.util.getOrFail
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.security.MessageDigest

/** Callers the hub knows. Each has its own token, and its own name in the audit log. */
data class Caller(val name: String, val token: String)

const val PHONE_APP = "phone-app"
const val AGENT = "agent"
private const val SESSION_SEEN_KEY = "session_seen_at"

/**
 * Everything the hub serves.
 * - [mac]: the Mac SQLite source (raw, not audited; the hub audits per caller).
 * - [jira]: built from the Mac's .env, or null when Jira is not configured there.
 */
class Hub(
    val mac: TaskSource,
    val jira: TaskSource?,
    val hubDb: HubDb,
    val audit: AuditLog,
    val callers: List<Caller>,
    val io: CoroutineDispatcher,
    /** Compiles photos to [ImageSpec] for whoever uploads them (the Mac source, the phone). */
    val images: ImageCompiler = JvmImageCompiler(),
    /** Hands the mail keys to the phone; null when the Mac has no mail configured. */
    val mailKeys: (suspend () -> MailSecrets)? = null,
    /** Answers questions about the user's Outlook on this Mac; null when disabled. */
    val mailbox: (suspend (String) -> String)? = null,
) {
    /**
     * Moves on every change a phone cares about (alarms, reports, routines). Starts at the boot
     * time so a restart never looks like going back.
     */
    val changes = MutableStateFlow(System.currentTimeMillis())

    /** The Cloudflare tunnel, once it is up: its address and the remote key. */
    val remote = MutableStateFlow<RemoteLink?>(null)

    /** When pairing the phone through the tunnel was last offered; null once the phone handled it. */
    val remoteOffer = MutableStateFlow<Long?>(null)

    fun bump() = changes.update { maxOf(it + 1, System.currentTimeMillis()) }
}

/** The tunnel's address and key. Never printed. */
class RemoteLink(val url: String, val key: String) {
    override fun toString() = "RemoteLink($url, key=***)"
}

/**
 * Everything the hub serves. [lan] is false on the tunnel listener: the routes that hand out the
 * tunnel's key exist only on the home network.
 */
fun Application.hubModule(hub: Hub, lan: Boolean = true) {
    install(ContentNegotiation) { json(AppJson) }
    install(StatusPages) {
        exception<TaskSourceException> { call, e -> call.respondText(e.message.orEmpty(), status = HttpStatusCode.BadRequest) }
        exception<UnknownSource> { call, e -> call.respondText(e.message.orEmpty(), status = HttpStatusCode.NotFound) }
        exception<Forbidden> { call, e -> call.respondText(e.message.orEmpty(), status = HttpStatusCode.Forbidden) }
        exception<AmbiguousRef> { call, e -> call.respondText(e.message.orEmpty(), status = HttpStatusCode.Conflict) }
    }
    install(Authentication) {
        bearer {
            authenticate { cred ->
                hub.callers.firstOrNull { constantTimeEquals(cred.token, it.token) }?.let { UserIdPrincipal(it.name) }
                    ?: run {
                        hub.audit.record("HUB", "auth_failed", detail = request.local.remoteAddress, error = TaskSourceException("bad token"))
                        null
                    }
            }
        }
    }
    routing {
        get("/health") { call.respondText("ok") }
        authenticate {
            route("/v1") {
                get("/whoami") { call.respond(mapOf("caller" to call.caller())) }
                get("/sources") {
                    call.respond(
                        listOf(
                            SourceInfo(SourceKind.JIRA, "Jira", hub.jira != null, if (hub.jira != null) "Jira Cloud vía el hub" else "Jira no está configurado en el .env del Mac"),
                            SourceInfo(SourceKind.MAC, "Mac", true, "SQLite en el Mac"),
                            PhoneRelaySource.status(hub.hubDb, hub.io).let {
                                SourceInfo(SourceKind.PHONE, "Celular", true, "Copia del celular; ${it.pendingCommands} cambios en cola")
                            },
                        ),
                    )
                }
                route("/sources/{source}/tasks") { taskRoutes(hub) }
                get("/sources/{source}/attachments/{aid}") {
                    val img = call.source(hub).image(call.parameters.getOrFail("aid"), thumb = call.request.queryParameters["thumb"] == "true")
                    call.response.header(HttpHeaders.CacheControl, "private, max-age=31536000, immutable")
                    call.respondBytes(img.bytes, ContentType.parse(img.mime))
                }
                post("/images/compile") {
                    val upload = call.upload()
                    val img = hub.images.compile(upload)
                    hub.audit.asActor(call.caller()).record("HUB", "image_compile", img.filename, "in=${upload.bytes.size}B out=${img.data.size}B ${img.width}x${img.height} ${img.mime}")
                    call.respond(img.toDto())
                }
                route("/phone") {
                    get("/status") { call.respond(PhoneRelaySource.status(hub.hubDb, hub.io)) }
                    get("/commands") {
                        call.requireCaller(PHONE_APP)
                        call.respond(PhoneRelaySource.pending(hub.hubDb, hub.io))
                    }
                    post("/sync") {
                        call.requireCaller(PHONE_APP)
                        val body = call.receive<PhoneSyncRequest>()
                        val missing = PhoneRelaySource.acceptSync(hub.hubDb, hub.io, body.results, body.tasks)
                        hub.audit.asActor(call.caller()).record(
                            "PHONE", "sync",
                            detail = "results=${body.results.size} failed=${body.results.count { !it.ok }} tasks=${body.tasks.size} missingPhotos=${missing.size}",
                        )
                        call.respond(PhoneSyncResponse(missing))
                    }
                    put("/photos/{aid}") {
                        call.requireCaller(PHONE_APP)
                        val aid = call.parameters.getOrFail("aid")
                        val mime = call.request.contentType().withoutParameters().toString()
                        if (!mime.startsWith("image/")) throw TaskSourceException("La foto debe ser una imagen")
                        val bytes = call.upload().bytes
                        if (!PhoneRelaySource.storePhoto(hub.hubDb, hub.io, aid, mime, bytes)) {
                            throw TaskSourceException("El hub no espera la foto $aid")
                        }
                        hub.audit.asActor(call.caller()).record("PHONE", "photo_mirror", aid, "${bytes.size}B $mime")
                        call.respond(HttpStatusCode.NoContent)
                    }
                }
                route("/reports") {
                    get {
                        val after = call.request.queryParameters["after"]?.toLongOrNull() ?: 0
                        val limit = call.request.queryParameters["limit"]?.toLongOrNull()?.coerceIn(1, 200) ?: 50
                        call.respond(withContext(hub.io) { hub.hubDb.hubQueries.reportsAfter(after, limit).executeAsList().map { it.toReport() } })
                    }
                    post { call.respond(HttpStatusCode.Created, hub.saveReport(call.caller(), call.receive<ReportInput>())) }
                    delete {
                        val removed = withContext(hub.io) {
                            hub.hubDb.transactionWithResult {
                                hub.hubDb.hubQueries.reportCount().executeAsOne().also { hub.hubDb.hubQueries.reportClear() }
                            }
                        }
                        hub.audit.asActor(call.caller()).record("HUB", "reports_clear", detail = "removed=$removed")
                        hub.bump()
                        call.respond(HttpStatusCode.NoContent)
                    }
                }
                route("/routines") { routineRoutes(hub) }
                route("/alarms") { alarmRoutes(hub) }
                route("/changes") { changeRoutes(hub) }
                route("/mail") { mailRoutes(hub) }
                get("/refs/{tag}") { call.respond(hub.resolve(call.caller(), call.parameters.getOrFail("tag"))) }
                route("/session") {
                    get {
                        val seen = withContext(hub.io) { hub.hubDb.hubQueries.stateGet(SESSION_SEEN_KEY).executeAsOneOrNull()?.toLongOrNull() }
                        call.respond(SessionInfo(seen))
                    }
                    post("/heartbeat") {
                        call.requireCaller(AGENT)
                        withContext(hub.io) { hub.hubDb.hubQueries.stateSet(SESSION_SEEN_KEY, System.currentTimeMillis().toString()) }
                        hub.audit.asActor(call.caller()).record("HUB", "session_heartbeat")
                        call.respond(HttpStatusCode.NoContent)
                    }
                }
                if (lan) route("/remote") { remoteRoutes(hub) }
                get("/audit") {
                    call.respond(hub.audit.latest(call.request.queryParameters["limit"]?.toLongOrNull()?.coerceIn(1, 1000) ?: 200))
                }
            }
        }
    }
}

/**
 * Pairing the phone through the tunnel without copying anything: the computer (Claude, or the
 * user) offers it, the phone sees the change, asks the user, and reads the address and key here.
 */
private fun Route.remoteRoutes(hub: Hub) {
    get {
        call.requireCaller(PHONE_APP)
        val link = hub.remote.value ?: return@get call.respondText("El túnel está apagado", status = HttpStatusCode.NotFound)
        call.respond(RemoteInfo(link.url, link.key, hub.remoteOffer.value))
    }
    post("/offer") {
        if (hub.remote.value == null) return@post call.respondText("El túnel está apagado (HUB_TUNNEL=on)", status = HttpStatusCode.Conflict)
        hub.remoteOffer.value = System.currentTimeMillis()
        hub.audit.asActor(call.caller()).record("HUB", "remote_offer")
        hub.bump()
        call.respond(HttpStatusCode.NoContent)
    }
    delete("/offer") {
        call.requireCaller(PHONE_APP)
        hub.remoteOffer.value = null
        hub.audit.asActor(call.caller()).record("HUB", "remote_offer_handled")
        call.respond(HttpStatusCode.NoContent)
    }
}

private fun Route.taskRoutes(hub: Hub) {
    get { call.respond(call.source(hub).list()) }
    post { call.respond(call.source(hub).create(call.receive<NewTask>())) }
    get("/{id}/statuses") { call.respond(call.source(hub).statuses(call.id())) }
    post("/{id}/status") { call.respond(call.source(hub).setStatus(call.id(), call.receive<StatusChange>().status)) }
    delete("/{id}") {
        call.source(hub).delete(call.id())
        call.respond(HttpStatusCode.NoContent)
    }
    post("/{id}/attachments") { call.respond(call.source(hub).attach(call.id(), call.upload())) }
    delete("/{id}/attachments/{aid}") {
        call.source(hub).detach(call.id(), call.parameters.getOrFail("aid"))
        call.respond(HttpStatusCode.NoContent)
    }
}

/** A raw image body: bytes, Content-Type, and the file name from [FILENAME_HEADER]. */
private suspend fun ApplicationCall.upload(): ImageUpload {
    request.contentLength()?.let { if (it > ImageSpec.MAX_UPLOAD_BYTES) throw TaskSourceException("La foto pesa más de 25 MB") }
    val name = request.headers[FILENAME_HEADER]?.decodeURLQueryComponent().orEmpty().ifBlank { "foto" }
    val mime = request.contentType().withoutParameters().toString()
    return ImageUpload(name, mime, receive<ByteArray>())
}

/**
 * Turns a tag like [jira:k2x7] into its task. Tags are derived, so this lists the tag's source and
 * matches; two matches (a code collision) is a 409 with the candidates, never a guess.
 */
internal suspend fun Hub.resolve(who: String, raw: String): TaskItem {
    val ref = TaskRef.parse(raw) ?: throw TaskSourceException("No es un tag válido: $raw (formato [jira|mac|cel|otherpc:xxxx])")
    val raw0 = when (ref.scheme.kind) {
        SourceKind.MAC -> mac
        SourceKind.JIRA -> jira ?: throw TaskSourceException("Jira no está configurado en el .env del Mac")
        SourceKind.PHONE -> PhoneRelaySource(hubDb, io, requestedBy = who)
        null -> throw UnknownSource("La fuente ${ref.scheme.key} todavía no está conectada al hub")
    }
    val matches = AuditedTaskSource(raw0, audit.asActor(who)).list().filter { it.ref == ref }
    return when (matches.size) {
        1 -> matches.single()
        0 -> throw UnknownSource("No hay ninguna tarea con el tag $ref")
        else -> throw AmbiguousRef("El tag $ref coincide con ${matches.joinToString { it.id }}; usa el id")
    }
}

internal class AmbiguousRef(message: String) : Exception(message)

/** Validates and stores a report, audited under [who]. Shared by agents and routine runs. */
internal suspend fun Hub.saveReport(who: String, input: ReportInput): Report {
    val title = input.title.trim()
    if (title.isEmpty() || title.length > REPORT_TITLE_MAX) throw TaskSourceException("El título del avance debe tener entre 1 y $REPORT_TITLE_MAX caracteres")
    if (input.body.length > REPORT_BODY_MAX) throw TaskSourceException("El cuerpo del avance supera $REPORT_BODY_MAX caracteres")
    val saved = withContext(io) {
        hubDb.transactionWithResult {
            hubDb.hubQueries.reportInsert(System.currentTimeMillis(), who, input.kind.name, title, input.body, input.source, input.taskId)
            val id = hubDb.hubQueries.reportLastId().executeAsOne()
            hubDb.hubQueries.reportById(id).executeAsOne().toReport()
        }
    }
    audit.asActor(who).record("HUB", "report", saved.id.toString(), "kind=${input.kind}")
    bump()
    return saved
}

private fun dev.ossavemu.backlog.hub.Report.toReport() = Report(
    id = id,
    at = at,
    author = author,
    kind = runCatching { ReportKind.valueOf(kind) }.getOrDefault(ReportKind.PROGRESS),
    title = title,
    body = body,
    source = source,
    taskId = task_id,
)

internal class UnknownSource(message: String) : Exception(message)
internal class Forbidden(message: String) : Exception(message)

internal fun ApplicationCall.caller(): String =
    checkNotNull(principal<UserIdPrincipal>()) { "Route reached without authentication" }.name
internal fun ApplicationCall.id(): String = parameters.getOrFail("id")
internal fun ApplicationCall.requireCaller(name: String) {
    if (caller() != name) throw Forbidden("Solo $name puede usar esta ruta")
}

/** Picks the source from the path and wraps it so every call is audited under the caller's name. */
private fun ApplicationCall.source(hub: Hub): TaskSource {
    val who = caller()
    val raw = when (parameters["source"]) {
        "mac" -> hub.mac
        "jira" -> hub.jira ?: throw TaskSourceException("Jira no está configurado en el .env del Mac")
        "phone" -> PhoneRelaySource(hub.hubDb, hub.io, requestedBy = who)
        else -> throw UnknownSource("Fuente desconocida: ${parameters["source"]} (usa jira, mac o phone)")
    }
    return AuditedTaskSource(raw, hub.audit.asActor(who))
}

private fun constantTimeEquals(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
