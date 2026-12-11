package dev.ossavemu.backlog.server

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.ossavemu.backlog.core.AppJson
import dev.ossavemu.backlog.core.AuditLog
import dev.ossavemu.backlog.core.AuditedTaskSource
import dev.ossavemu.backlog.core.NewTask
import dev.ossavemu.backlog.core.SourceKind
import dev.ossavemu.backlog.core.SqlTaskSource
import dev.ossavemu.backlog.core.StatusChange
import dev.ossavemu.backlog.core.TaskSource
import dev.ossavemu.backlog.core.TaskSourceException
import dev.ossavemu.backlog.db.TaskDb
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.UserIdPrincipal
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.bearer
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.Dispatchers
import java.io.File
import java.security.MessageDigest
import java.util.Properties

internal val MAC_SEED = listOf(
    NewTask("Revisar PRs abiertas", "Tarea de ejemplo guardada en el Mac."),
    NewTask("Dejar el Mac despierto para el control remoto", "Ver docs/REMOTE-CONTROL.md"),
)

fun main() {
    val env = loadEnv(File(".env"))
    val token = env["MAC_SERVER_TOKEN"].orEmpty()
    require(token.length >= 24) { "MAC_SERVER_TOKEN must be set in .env (24+ chars)" }
    val port = env["MAC_SERVER_PORT"]?.toIntOrNull() ?: 8790
    val dbFile = env["MAC_DB_PATH"]?.takeIf { it.isNotBlank() }?.let(::File)
        ?: File(System.getProperty("user.home"), ".local/share/backlog-agent/mac-tasks.db")
    dbFile.parentFile.mkdirs()

    val driver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}", Properties(), TaskDb.Schema)
    val db = TaskDb(driver)
    val audit = AuditLog(db, actor = "mac-server", io = Dispatchers.IO)
    val source = AuditedTaskSource(SqlTaskSource(db, SourceKind.MAC, Dispatchers.IO, MAC_SEED), audit)
    println("Mac task DB: ${dbFile.absolutePath}")

    embeddedServer(CIO, port = port, host = "0.0.0.0") { backlogModule(source, audit, token) }
        .start(wait = true)
}

/** HTTP surface of the Mac task database. Everything except /health needs the bearer token. */
fun Application.backlogModule(source: TaskSource, audit: AuditLog, token: String) {
    install(ContentNegotiation) { json(AppJson) }
    install(StatusPages) {
        exception<TaskSourceException> { call, e -> call.respondText(e.message.orEmpty(), status = HttpStatusCode.BadRequest) }
    }
    install(Authentication) {
        bearer {
            authenticate { cred ->
                if (constantTimeEquals(cred.token, token)) {
                    UserIdPrincipal("phone")
                } else {
                    audit.record("MAC", "auth_failed", detail = request.local.remoteAddress, error = TaskSourceException("bad token"))
                    null
                }
            }
        }
    }
    routing {
        get("/health") { call.respondText("ok") }
        authenticate {
            get("/tasks") { call.respond(source.list()) }
            get("/audit") { call.respond(audit.latest(call.request.queryParameters["limit"]?.toLongOrNull() ?: 200)) }
            post("/tasks") { call.respond(source.create(call.receive<NewTask>())) }
            delete("/tasks/{id}") {
                source.delete(call.parameters["id"]!!)
                call.respond(HttpStatusCode.NoContent)
            }
            get("/tasks/{id}/statuses") { call.respond(source.statuses(call.parameters["id"]!!)) }
            post("/tasks/{id}/status") {
                call.respond(source.setStatus(call.parameters["id"]!!, call.receive<StatusChange>().status))
            }
        }
    }
}

private fun constantTimeEquals(a: String, b: String) =
    MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

/** Minimal KEY=VALUE reader; real environment variables win over the file. */
private fun loadEnv(file: File): Map<String, String> {
    val fromFile = if (file.exists()) {
        file.readLines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && "=" in it }
            .associate { it.substringBefore("=").trim() to it.substringAfter("=").trim() }
    } else emptyMap()
    return fromFile + System.getenv()
}
