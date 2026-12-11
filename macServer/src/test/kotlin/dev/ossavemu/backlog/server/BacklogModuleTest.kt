package dev.ossavemu.backlog.server

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.ossavemu.backlog.core.AppJson
import dev.ossavemu.backlog.core.AuditEntry
import dev.ossavemu.backlog.core.AuditLog
import dev.ossavemu.backlog.core.AuditedTaskSource
import dev.ossavemu.backlog.core.NewTask
import dev.ossavemu.backlog.core.SourceKind
import dev.ossavemu.backlog.core.SqlTaskSource
import dev.ossavemu.backlog.core.StatusChange
import dev.ossavemu.backlog.core.TaskItem
import dev.ossavemu.backlog.db.TaskDb
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.Dispatchers
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BacklogModuleTest {
    private val token = "test-token-0123456789abcdef"

    private fun ApplicationTestBuilder.setUp() = run {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), TaskDb.Schema)
        val db = TaskDb(driver)
        val audit = AuditLog(db, "mac-server", Dispatchers.IO)
        val source = AuditedTaskSource(SqlTaskSource(db, SourceKind.MAC, Dispatchers.IO, MAC_SEED), audit)
        application { backlogModule(source, audit, token) }
        createClient { install(ContentNegotiation) { json(AppJson) } }
    }

    @Test
    fun healthIsOpenAndTasksNeedToken() = testApplication {
        val client = setUp()
        assertEquals(HttpStatusCode.OK, client.get("/health").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/tasks").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/tasks") { bearerAuth("wrong") }.status)
    }

    @Test
    fun seedCreateAndMoveStatus() = testApplication {
        val client = setUp()
        val seeded: List<TaskItem> = client.get("/tasks") { bearerAuth(token) }.body()
        assertEquals(MAC_SEED.size, seeded.size)

        val created: TaskItem = client.post("/tasks") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(NewTask("Nueva desde el test", "detalle"))
        }.body()
        assertEquals("Por hacer", created.status)
        assertEquals(SourceKind.MAC, created.source)

        val statuses: List<String> = client.get("/tasks/${created.id}/statuses") { bearerAuth(token) }.body()
        assertTrue("En curso" in statuses)

        val moved: TaskItem = client.post("/tasks/${created.id}/status") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(StatusChange("En curso"))
        }.body()
        assertEquals("En curso", moved.status)

        val all: List<TaskItem> = client.get("/tasks") { bearerAuth(token) }.body()
        assertEquals(MAC_SEED.size + 1, all.size)
    }

    @Test
    fun rejectsUnknownStatusAndEmptyTitle() = testApplication {
        val client = setUp()
        val id = client.get("/tasks") { bearerAuth(token) }.body<List<TaskItem>>().first().id
        val bad = client.post("/tasks/$id/status") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(StatusChange("Inventado"))
        }
        assertEquals(HttpStatusCode.BadRequest, bad.status)
        val empty = client.post("/tasks") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(NewTask("   "))
        }
        assertEquals(HttpStatusCode.BadRequest, empty.status)
    }

    @Test
    fun deleteRemovesTaskAndIsAudited() = testApplication {
        val client = setUp()
        val id = client.get("/tasks") { bearerAuth(token) }.body<List<TaskItem>>().first().id
        assertEquals(HttpStatusCode.Unauthorized, client.delete("/tasks/$id").status)
        assertEquals(HttpStatusCode.NoContent, client.delete("/tasks/$id") { bearerAuth(token) }.status)
        val left: List<TaskItem> = client.get("/tasks") { bearerAuth(token) }.body()
        assertTrue(left.none { it.id == id })
        assertEquals(HttpStatusCode.BadRequest, client.delete("/tasks/$id") { bearerAuth(token) }.status)
        val log: List<AuditEntry> = client.get("/audit") { bearerAuth(token) }.body()
        assertEquals(listOf("delete:ok", "delete:error"), log.filter { it.action == "delete" }.reversed().map { "${it.action}:${it.outcome}" })
        assertTrue(log.filter { it.action == "delete" }.all { it.target == id })
    }

    @Test
    fun auditRecordsEveryActionIncludingFailures() = testApplication {
        val client = setUp()
        client.get("/tasks") { bearerAuth("wrong") }
        val id = client.get("/tasks") { bearerAuth(token) }.body<List<TaskItem>>().first().id
        client.post("/tasks/$id/status") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(StatusChange("En curso"))
        }
        client.post("/tasks/$id/status") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(StatusChange("Inventado"))
        }
        val log: List<AuditEntry> = client.get("/audit") { bearerAuth(token) }.body()
        val actions = log.reversed().map { "${it.action}:${it.outcome}" }
        assertEquals(listOf("auth_failed:error", "list:ok", "set_status:ok", "set_status:error"), actions)
        assertTrue(log.all { it.actor == "mac-server" && it.source == "MAC" })
        assertTrue(log.none { token in (it.detail.orEmpty() + it.error.orEmpty()) })
    }
}
