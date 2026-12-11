package dev.ossavemu.backlog.server

import io.ktor.http.encodeURLParameter
import io.ktor.client.request.header
import dev.ossavemu.backlog.core.dbImageUrl
import dev.ossavemu.backlog.core.ImageSpec
import dev.ossavemu.backlog.core.CompiledImageDto
import dev.ossavemu.backlog.core.TaskAttachment
import dev.ossavemu.backlog.core.FILENAME_HEADER
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.ossavemu.backlog.core.AppJson
import dev.ossavemu.backlog.core.AuditEntry
import dev.ossavemu.backlog.core.AuditLog
import dev.ossavemu.backlog.core.MacConfig
import dev.ossavemu.backlog.core.NewTask
import dev.ossavemu.backlog.core.PhoneCommand
import dev.ossavemu.backlog.core.PhoneStatus
import dev.ossavemu.backlog.core.Alarm
import dev.ossavemu.backlog.core.AlarmFired
import dev.ossavemu.backlog.core.Changes
import dev.ossavemu.backlog.core.Cleared
import dev.ossavemu.backlog.core.NewAlarm
import dev.ossavemu.backlog.core.NewRoutine
import dev.ossavemu.backlog.core.PhoneSync
import dev.ossavemu.backlog.core.Routine
import dev.ossavemu.backlog.core.RoutinePatch
import dev.ossavemu.backlog.core.RoutineRun
import dev.ossavemu.backlog.core.RoutineSync
import dev.ossavemu.backlog.core.SessionInfo
import dev.ossavemu.backlog.core.Report
import dev.ossavemu.backlog.core.ReportInput
import dev.ossavemu.backlog.core.ReportKind
import dev.ossavemu.backlog.core.SourceInfo
import dev.ossavemu.backlog.core.SourceKind
import dev.ossavemu.backlog.core.SqlTaskSource
import dev.ossavemu.backlog.core.StatusChange
import dev.ossavemu.backlog.core.TaskItem
import dev.ossavemu.backlog.core.TaskRef
import dev.ossavemu.backlog.core.TaskSource
import dev.ossavemu.backlog.core.TaskSourceException
import dev.ossavemu.backlog.db.TaskDb
import dev.ossavemu.backlog.hub.HubDb
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.request
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.encodeURLPathPart
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import java.util.Properties
import dev.ossavemu.backlog.core.PhoneSyncRequest
import dev.ossavemu.backlog.core.PhoneSyncResponse
import io.ktor.client.request.put
import dev.ossavemu.backlog.core.ImageUpload
import dev.ossavemu.backlog.core.MailRecord
import dev.ossavemu.backlog.core.MailSecrets
import dev.ossavemu.backlog.core.MailLogAccepted
import dev.ossavemu.backlog.core.MailboxQuestion
import dev.ossavemu.backlog.core.MailboxAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val PHONE_TOKEN = "phone-token-0123456789abcdef"
private const val AGENT_TOKEN = "agent-token-0123456789abcdef"

/** In-memory stand-in for Jira so tests never touch a real site. */
private class FakeJira : TaskSource {
    override val kind = SourceKind.JIRA
    val items = mutableListOf(TaskItem("SCRUM-1", "Ticket de prueba", status = "Por hacer", source = SourceKind.JIRA))
    override suspend fun list() = items.toList()
    override suspend fun create(task: NewTask) =
        TaskItem("SCRUM-${items.size + 1}", task.title, task.description, "Por hacer", SourceKind.JIRA).also { items += it }
    override suspend fun statuses(id: String) = listOf("En curso", "En revisión", "Finalizado")
    override suspend fun setStatus(id: String, status: String): TaskItem {
        val i = items.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: throw TaskSourceException("No existe $id")
        return items[i].copy(status = status).also { items[i] = it }
    }
    override suspend fun delete(id: String) {
        if (!items.removeAll { it.id == id }) throw TaskSourceException("No existe $id")
    }
}

private class Env(val client: HttpClient, val phoneDb: TaskDb)

private fun ApplicationTestBuilder.setUp(jira: TaskSource? = FakeJira(), mailKeys: (suspend () -> MailSecrets)? = null, mailbox: (suspend (String) -> String)? = null): Env {
    val taskDb = TaskDb(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), TaskDb.Schema))
    val hubDb = HubDb(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), HubDb.Schema))
    val hub = Hub(
        mac = SqlTaskSource(taskDb, SourceKind.MAC, Dispatchers.IO, MAC_SEED, compiler = JvmImageCompiler()),
        jira = jira,
        hubDb = hubDb,
        audit = AuditLog(taskDb, "hub", Dispatchers.IO),
        callers = listOf(Caller(PHONE_APP, PHONE_TOKEN), Caller(AGENT, AGENT_TOKEN)),
        io = Dispatchers.IO,
        mailKeys = mailKeys,
        mailbox = mailbox,
    )
    application { hubModule(hub) }
    val client = createClient { install(ContentNegotiation) { json(AppJson) } }
    val phoneDb = TaskDb(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), TaskDb.Schema))
    return Env(client, phoneDb)
}

private suspend fun HttpClient.send(verb: HttpMethod, path: String, token: String): HttpResponse =
    request(path) {
        method = verb
        bearerAuth(token)
    }

/** Sends [body] as JSON; reified so the serializer comes from the static type, never from a cast. */
private suspend inline fun <reified B> HttpClient.send(verb: HttpMethod, path: String, token: String, body: B): HttpResponse =
    request(path) {
        method = verb
        bearerAuth(token)
        contentType(ContentType.Application.Json)
        setBody(body)
    }

class HubModuleTest {

    @Test
    fun healthIsOpenEverythingElseNeedsAKnownToken() = testApplication {
        val c = setUp().client
        assertEquals(HttpStatusCode.OK, c.get("/health").status)
        assertEquals(HttpStatusCode.Unauthorized, c.get("/v1/sources").status)
        assertEquals(HttpStatusCode.Unauthorized, c.send(HttpMethod.Get, "/v1/sources", "nope").status)
        assertEquals(mapOf("caller" to "agent"), c.send(HttpMethod.Get, "/v1/whoami", AGENT_TOKEN).body<Map<String, String>>())
        assertEquals(mapOf("caller" to "phone-app"), c.send(HttpMethod.Get, "/v1/whoami", PHONE_TOKEN).body<Map<String, String>>())
    }

    @Test
    fun agentCanReadAndWriteMacAndJiraAndEveryCallIsAuditedUnderItsName() = testApplication {
        val c = setUp().client
        val sources: List<SourceInfo> = c.send(HttpMethod.Get, "/v1/sources", AGENT_TOKEN).body()
        assertEquals(listOf(SourceKind.JIRA, SourceKind.MAC, SourceKind.PHONE), sources.map { it.kind })
        assertTrue(sources.all { it.available })

        val mac: TaskItem = c.send(HttpMethod.Post, "/v1/sources/mac/tasks", AGENT_TOKEN, NewTask("Desde el agente")).body()
        assertEquals("Por hacer", mac.status)
        val moved: TaskItem = c.send(HttpMethod.Post, "/v1/sources/mac/tasks/${mac.id}/status", AGENT_TOKEN, StatusChange("Finalizado")).body()
        assertEquals("Finalizado", moved.status)
        assertEquals(HttpStatusCode.NoContent, c.send(HttpMethod.Delete, "/v1/sources/mac/tasks/${mac.id}", AGENT_TOKEN).status)

        val jira: List<TaskItem> = c.send(HttpMethod.Get, "/v1/sources/jira/tasks", AGENT_TOKEN).body()
        assertEquals("SCRUM-1", jira.single().id)
        val ticket: TaskItem = c.send(HttpMethod.Post, "/v1/sources/jira/tasks", AGENT_TOKEN, NewTask("Nuevo ticket")).body()
        assertEquals(SourceKind.JIRA, ticket.source)

        assertEquals(HttpStatusCode.NotFound, c.send(HttpMethod.Get, "/v1/sources/trello/tasks", AGENT_TOKEN).status)

        val log: List<AuditEntry> = c.send(HttpMethod.Get, "/v1/audit", AGENT_TOKEN).body()
        val agentActions = log.filter { it.actor == AGENT }.reversed().map { "${it.source}:${it.action}:${it.outcome}" }
        assertEquals(listOf("MAC:create:ok", "MAC:set_status:ok", "MAC:delete:ok", "JIRA:list:ok", "JIRA:create:ok"), agentActions)
    }

    @Test
    fun jiraIsReportedUnavailableWhenNotConfigured() = testApplication {
        val c = setUp(jira = null).client
        val sources: List<SourceInfo> = c.send(HttpMethod.Get, "/v1/sources", AGENT_TOKEN).body()
        assertEquals(false, sources.first { it.kind == SourceKind.JIRA }.available)
        assertEquals(HttpStatusCode.BadRequest, c.send(HttpMethod.Get, "/v1/sources/jira/tasks", AGENT_TOKEN).status)
    }

    @Test
    fun onlyThePhoneAppCanPullCommandsOrUploadSnapshots() = testApplication {
        val c = setUp().client
        assertEquals(HttpStatusCode.Forbidden, c.send(HttpMethod.Get, "/v1/phone/commands", AGENT_TOKEN).status)
        assertEquals(HttpStatusCode.OK, c.send(HttpMethod.Get, "/v1/phone/commands", PHONE_TOKEN).status)
    }

    @Test
    fun agentChangesReachThePhoneDatabaseThroughTheQueue() = testApplication {
        val env = setUp()
        val c = env.client
        val phone = SqlTaskSource(env.phoneDb, SourceKind.PHONE, Dispatchers.IO, listOf(NewTask("Ya estaba en el celular")))
        val phoneAudit = AuditLog(env.phoneDb, "phone", Dispatchers.IO)
        val sync = PhoneSync(c, MacConfig("http://localhost", PHONE_TOKEN), phone, phoneAudit)

        // First sync uploads the phone's snapshot so the agent can see it.
        assertEquals(0, sync.sync())
        val mirror: List<TaskItem> = c.send(HttpMethod.Get, "/v1/sources/phone/tasks", AGENT_TOKEN).body()
        assertEquals(listOf("Ya estaba en el celular"), mirror.map { it.title })

        // Agent queues three changes.
        val created: TaskItem = c.send(HttpMethod.Post, "/v1/sources/phone/tasks", AGENT_TOKEN, NewTask("Creada por Claude", "nota")).body()
        c.send(HttpMethod.Post, "/v1/sources/phone/tasks/${created.id}/status", AGENT_TOKEN, StatusChange("En curso"))
        c.send(HttpMethod.Delete, "/v1/sources/phone/tasks/${mirror.single().id}", AGENT_TOKEN)
        assertEquals(3, c.send(HttpMethod.Get, "/v1/phone/status", AGENT_TOKEN).body<PhoneStatus>().pendingCommands)
        val queued: List<PhoneCommand> = c.send(HttpMethod.Get, "/v1/phone/commands", PHONE_TOKEN).body()
        assertTrue(queued.all { it.requestedBy == AGENT })

        // Phone syncs: applies all three in order, with the same task id the agent got.
        assertEquals(3, sync.sync())
        val onPhone = phone.list()
        assertEquals(listOf(created.id to "En curso"), onPhone.map { it.id to it.status })
        val status: PhoneStatus = c.send(HttpMethod.Get, "/v1/phone/status", AGENT_TOKEN).body()
        assertEquals(0, status.pendingCommands)
        assertEquals(1, status.mirroredTasks)

        // The phone's own audit says who asked for each change.
        val phoneLog = phoneAudit.latest().reversed().filter { it.actor == "agent-via-hub" }.map { it.action }
        assertEquals(listOf("create", "set_status", "delete"), phoneLog)
    }

    @Test
    fun commandsQueuedDuringASyncSurviveTheSnapshotReplacement() = testApplication {
        val env = setUp()
        val c = env.client
        val phone = SqlTaskSource(env.phoneDb, SourceKind.PHONE, Dispatchers.IO, listOf(NewTask("Tarea")))
        PhoneSync(c, MacConfig("http://localhost", PHONE_TOKEN), phone, AuditLog(env.phoneDb, "phone", Dispatchers.IO)).sync()
        val id = phone.list().single().id

        // The agent queues a change, then a snapshot arrives that does not include it yet.
        c.send(HttpMethod.Post, "/v1/sources/phone/tasks/$id/status", AGENT_TOKEN, StatusChange("Finalizado"))
        val stale = phone.list()
        c.send(HttpMethod.Post, "/v1/phone/sync", PHONE_TOKEN, dev.ossavemu.backlog.core.PhoneSyncRequest(emptyList(), stale))

        val mirror: List<TaskItem> = c.send(HttpMethod.Get, "/v1/sources/phone/tasks", AGENT_TOKEN).body()
        assertEquals("Finalizado", mirror.single().status)
        assertEquals(1, c.send(HttpMethod.Get, "/v1/phone/status", AGENT_TOKEN).body<PhoneStatus>().pendingCommands)
    }

    @Test
    fun failedLoginsAndFailedCommandsAreAudited() = testApplication {
        val c = setUp().client
        c.send(HttpMethod.Get, "/v1/sources", "wrong-token")
        c.send(HttpMethod.Post, "/v1/sources/mac/tasks/does-not-exist/status", AGENT_TOKEN, StatusChange("Finalizado"))
        val log: List<AuditEntry> = c.send(HttpMethod.Get, "/v1/audit", PHONE_TOKEN).body()
        assertTrue(log.any { it.action == "auth_failed" && it.outcome == "error" })
        assertTrue(log.any { it.actor == AGENT && it.action == "set_status" && it.outcome == "error" })
        assertTrue(log.none { (it.detail.orEmpty() + it.error.orEmpty()).contains("token-0123") })
    }

    @Test
    fun agentReportsAreStoredInOrderAndReadIncrementally() = testApplication {
        val c = setUp().client
        val first = c.send(HttpMethod.Post, "/v1/reports", AGENT_TOKEN, ReportInput(ReportKind.PROGRESS, "Empecé SCRUM-1", source = "jira", taskId = "SCRUM-1"))
        assertEquals(HttpStatusCode.Created, first.status)
        val a: Report = first.body()
        assertEquals(AGENT, a.author)
        val b: Report = c.send(HttpMethod.Post, "/v1/reports", AGENT_TOKEN, ReportInput(ReportKind.DONE, "Terminé SCRUM-1", "Tests en verde")).body()
        assertTrue(b.id > a.id)

        // The phone reads newest first, and only what it has not seen.
        val all: List<Report> = c.send(HttpMethod.Get, "/v1/reports", PHONE_TOKEN).body()
        assertEquals(listOf(b.id, a.id), all.map { it.id })
        val newer: List<Report> = c.send(HttpMethod.Get, "/v1/reports?after=${a.id}", PHONE_TOKEN).body()
        assertEquals(listOf(ReportKind.DONE), newer.map { it.kind })

        val log: List<AuditEntry> = c.send(HttpMethod.Get, "/v1/audit", PHONE_TOKEN).body()
        assertEquals(2, log.count { it.actor == AGENT && it.action == "report" && it.outcome == "ok" })
    }

    @Test
    fun reportsNeedATitleAndATokenAndAKnownKind() = testApplication {
        val c = setUp().client
        assertEquals(HttpStatusCode.BadRequest, c.send(HttpMethod.Post, "/v1/reports", AGENT_TOKEN, ReportInput(title = "  ")).status)
        assertEquals(HttpStatusCode.BadRequest, c.send(HttpMethod.Post, "/v1/reports", AGENT_TOKEN, ReportInput(title = "x".repeat(201))).status)
        assertEquals(HttpStatusCode.Unauthorized, c.send(HttpMethod.Post, "/v1/reports", "nope", ReportInput(title = "hola")).status)
        val raw = c.post("/v1/reports") {
            bearerAuth(AGENT_TOKEN)
            contentType(ContentType.Application.Json)
            setBody("""{"kind":"PARTY","title":"hola"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, raw.status)
        assertEquals(0, c.send(HttpMethod.Get, "/v1/reports", PHONE_TOKEN).body<List<Report>>().size)
    }

    @Test
    fun theAppEditsRoutinesAndTheSessionAcknowledgesEachVersion() = testApplication {
        val c = setUp().client
        val created = c.send(HttpMethod.Post, "/v1/routines", PHONE_TOKEN, NewRoutine("Resumen diario", "0  9 * * 1-5", "Resume mis tareas en curso"))
        assertEquals(HttpStatusCode.Created, created.status)
        val r: Routine = created.body()
        assertEquals("0 9 * * 1-5", r.schedule)
        assertEquals("phone-app", r.createdBy)
        assertFalse(r.inSession)

        // The session applies version 1 and tells the hub which cron id it got.
        assertEquals(HttpStatusCode.NoContent, c.send(HttpMethod.Post, "/v1/routines/${r.id}/sync", AGENT_TOKEN, RoutineSync(1, "cron-7")).status)
        val synced: Routine = c.send(HttpMethod.Get, "/v1/routines", PHONE_TOKEN).body<List<Routine>>().single()
        assertTrue(synced.inSession)
        assertEquals("cron-7", synced.cronId)

        // Pausing bumps the version: the session has work to do again.
        val paused: Routine = c.send(HttpMethod.Post, "/v1/routines/${r.id}", PHONE_TOKEN, RoutinePatch(enabled = false)).body()
        assertEquals(2, paused.version)
        assertFalse(paused.enabled)
        assertFalse(paused.inSession)

        // The phone cannot acknowledge on the session's behalf, and no one can acknowledge the future.
        assertEquals(HttpStatusCode.Forbidden, c.send(HttpMethod.Post, "/v1/routines/${r.id}/sync", PHONE_TOKEN, RoutineSync(2)).status)
        assertEquals(HttpStatusCode.BadRequest, c.send(HttpMethod.Post, "/v1/routines/${r.id}/sync", AGENT_TOKEN, RoutineSync(9)).status)
    }

    @Test
    fun deletesStayVisibleToTheSessionUntilItAcknowledgesThem() = testApplication {
        val c = setUp().client
        val r: Routine = c.send(HttpMethod.Post, "/v1/routines", PHONE_TOKEN, NewRoutine("Revisar PRs", "*/30 * * * *", "Revisa PRs abiertas")).body()
        assertEquals(HttpStatusCode.NoContent, c.send(HttpMethod.Delete, "/v1/routines/${r.id}", PHONE_TOKEN).status)

        assertEquals(0, c.send(HttpMethod.Get, "/v1/routines", PHONE_TOKEN).body<List<Routine>>().size)
        val pending = c.send(HttpMethod.Get, "/v1/routines?deleted=true", AGENT_TOKEN).body<List<Routine>>().single()
        assertTrue(pending.deleted)
        assertEquals(HttpStatusCode.BadRequest, c.send(HttpMethod.Post, "/v1/routines/${r.id}", PHONE_TOKEN, RoutinePatch(enabled = false)).status)

        c.send(HttpMethod.Post, "/v1/routines/${r.id}/sync", AGENT_TOKEN, RoutineSync(pending.version))
        assertEquals(0, c.send(HttpMethod.Get, "/v1/routines?deleted=true", AGENT_TOKEN).body<List<Routine>>().size)
    }

    @Test
    fun aRoutineRunBecomesAReportForThePhone() = testApplication {
        val c = setUp().client
        val r: Routine = c.send(HttpMethod.Post, "/v1/routines", AGENT_TOKEN, NewRoutine("Resumen", "0 9 * * *", "Resume")).body()
        assertEquals(HttpStatusCode.Created, c.send(HttpMethod.Post, "/v1/routines/${r.id}/runs", AGENT_TOKEN, RoutineRun(false, "Jira no respondió")).status)
        val report = c.send(HttpMethod.Get, "/v1/reports", PHONE_TOKEN).body<List<Report>>().single()
        assertEquals(ReportKind.BLOCKED, report.kind)
        assertEquals("routine", report.source)
        assertEquals(r.id, report.taskId)
        val after = c.send(HttpMethod.Get, "/v1/routines", PHONE_TOKEN).body<List<Routine>>().single()
        assertEquals(false, after.lastRunOk)
        assertEquals("Jira no respondió", after.lastRunSummary)
    }

    @Test
    fun routinesRejectBadSchedulesAndEmptyFields() = testApplication {
        val c = setUp().client
        listOf(
            NewRoutine("x", "0 9 * *", "p"),
            NewRoutine("x", "61 9 * * *", "p"),
            NewRoutine("x", "0 9 * * mon", "p"),
            NewRoutine(" ", "0 9 * * *", "p"),
            NewRoutine("x", "0 9 * * *", "  "),
        ).forEach { bad ->
            assertEquals(HttpStatusCode.BadRequest, c.send(HttpMethod.Post, "/v1/routines", PHONE_TOKEN, bad).status, bad.toString())
        }
        assertEquals(HttpStatusCode.NotFound, c.send(HttpMethod.Delete, "/v1/routines/nope", PHONE_TOKEN).status)
    }

    @Test
    fun clearingReportsEmptiesTheFeedAndIsAudited() = testApplication {
        val c = setUp().client
        c.send(HttpMethod.Post, "/v1/reports", AGENT_TOKEN, ReportInput(title = "uno"))
        c.send(HttpMethod.Post, "/v1/reports", AGENT_TOKEN, ReportInput(title = "dos"))
        assertEquals(HttpStatusCode.NoContent, c.send(HttpMethod.Delete, "/v1/reports", PHONE_TOKEN).status)
        assertEquals(0, c.send(HttpMethod.Get, "/v1/reports", PHONE_TOKEN).body<List<Report>>().size)
        val log: List<AuditEntry> = c.send(HttpMethod.Get, "/v1/audit", PHONE_TOKEN).body()
        assertTrue(log.any { it.actor == PHONE_APP && it.action == "reports_clear" && it.detail == "removed=2" })
    }

    @Test
    fun onlyTheSessionCanCheckInAndThePhoneSeesWhen() = testApplication {
        val c = setUp().client
        assertEquals(SessionInfo(null), c.send(HttpMethod.Get, "/v1/session", PHONE_TOKEN).body<SessionInfo>())
        assertEquals(HttpStatusCode.Forbidden, c.send(HttpMethod.Post, "/v1/session/heartbeat", PHONE_TOKEN).status)
        val before = System.currentTimeMillis()
        assertEquals(HttpStatusCode.NoContent, c.send(HttpMethod.Post, "/v1/session/heartbeat", AGENT_TOKEN).status)
        assertTrue(assertNotNull(c.send(HttpMethod.Get, "/v1/session", PHONE_TOKEN).body<SessionInfo>().lastSeenAt) >= before)
    }

    @Test
    fun aTagResolvesToItsTaskInAnySource() = testApplication {
        val c = setUp().client
        val jiraTask = c.send(HttpMethod.Get, "/v1/sources/jira/tasks", AGENT_TOKEN).body<List<TaskItem>>().single()
        val tag = TaskRef.of(SourceKind.JIRA, jiraTask.id).toString()
        val found: TaskItem = c.send(HttpMethod.Get, "/v1/refs/${tag.encodeURLPathPart()}", AGENT_TOKEN).body()
        assertEquals(jiraTask.id, found.id)

        val mac = c.send(HttpMethod.Get, "/v1/sources/mac/tasks", AGENT_TOKEN).body<List<TaskItem>>().first()
        assertEquals(mac.id, c.send(HttpMethod.Get, "/v1/refs/${TaskRef.of(SourceKind.MAC, mac.id).toString().removeSurrounding("[", "]")}", AGENT_TOKEN).body<TaskItem>().id)

        assertEquals(HttpStatusCode.NotFound, c.send(HttpMethod.Get, "/v1/refs/jira:zzzz", AGENT_TOKEN).status)
        assertEquals(HttpStatusCode.BadRequest, c.send(HttpMethod.Get, "/v1/refs/jira:ZZ", AGENT_TOKEN).status)
        assertEquals(HttpStatusCode.NotFound, c.send(HttpMethod.Get, "/v1/refs/otherpc:ab12", AGENT_TOKEN).status)
    }

    @Test
    fun theAgentSchedulesAnAlarmInFiveSecondsAndThePhoneFiresIt() = testApplication {
        val c = setUp().client
        val before = System.currentTimeMillis()
        val created = c.send(HttpMethod.Post, "/v1/alarms", AGENT_TOKEN, NewAlarm("Prueba", inSeconds = 5))
        assertEquals(HttpStatusCode.Created, created.status)
        val a: Alarm = created.body()
        val at = assertNotNull(a.at)
        assertTrue(at in before + 5_000..System.currentTimeMillis() + 5_000)
        assertEquals(listOf(at), a.upcoming)
        assertEquals("agent", a.createdBy)

        // Only the phone acknowledges; a one-shot alarm leaves the queue once fired.
        assertEquals(HttpStatusCode.Forbidden, c.send(HttpMethod.Post, "/v1/alarms/${a.id}/fired", AGENT_TOKEN, AlarmFired(at)).status)
        assertEquals(HttpStatusCode.NoContent, c.send(HttpMethod.Post, "/v1/alarms/${a.id}/fired", PHONE_TOKEN, AlarmFired(at)).status)
        assertEquals(0, c.send(HttpMethod.Get, "/v1/alarms", PHONE_TOKEN).body<List<Alarm>>().size)
    }

    @Test
    fun aWeeklyAlarmStaysAndCountsItsFirings() = testApplication {
        val c = setUp().client
        val a: Alarm = c.send(HttpMethod.Post, "/v1/alarms", AGENT_TOKEN, NewAlarm("Actualiza dependencias", schedule = "0 9 * * 1")).body()
        assertTrue(a.recurring)
        assertEquals(5, a.upcoming.size)
        assertTrue(a.upcoming.zipWithNext().all { (x, y) -> y - x == 7 * 24 * 3600 * 1000L }, a.upcoming.toString())

        c.send(HttpMethod.Post, "/v1/alarms/${a.id}/fired", PHONE_TOKEN, AlarmFired(a.upcoming.first()))
        val after = c.send(HttpMethod.Get, "/v1/alarms", PHONE_TOKEN).body<List<Alarm>>().single()
        assertEquals(1, after.firedCount)
        assertEquals(a.upcoming.first(), after.lastFiredAt)
    }

    @Test
    fun alarmsRejectAmbiguousOrPastTimesAndTheQueueCanBeEmptied() = testApplication {
        val c = setUp().client
        listOf(
            NewAlarm("x"),
            NewAlarm("x", inSeconds = 5, schedule = "0 9 * * 1"),
            NewAlarm("x", at = System.currentTimeMillis() - 3_600_000),
            NewAlarm("x", inSeconds = -1),
            NewAlarm("x", schedule = "0 9 * *"),
            NewAlarm(" ", inSeconds = 5),
        ).forEach { assertEquals(HttpStatusCode.BadRequest, c.send(HttpMethod.Post, "/v1/alarms", AGENT_TOKEN, it).status, it.toString()) }

        c.send(HttpMethod.Post, "/v1/alarms", AGENT_TOKEN, NewAlarm("a", inSeconds = 60))
        c.send(HttpMethod.Post, "/v1/alarms", PHONE_TOKEN, NewAlarm("b", schedule = "0 9 * * 1"))
        assertEquals(Cleared(2), c.send(HttpMethod.Delete, "/v1/alarms", PHONE_TOKEN).body<Cleared>())
        assertEquals(0, c.send(HttpMethod.Get, "/v1/alarms", PHONE_TOKEN).body<List<Alarm>>().size)
        val log: List<AuditEntry> = c.send(HttpMethod.Get, "/v1/audit", PHONE_TOKEN).body()
        assertTrue(log.any { it.action == "alarm_clear" && it.detail == "removed=2" })
    }

    @Test
    fun theLongPollReturnsAsSoonAsSomethingChanges() = testApplication {
        val c = setUp().client
        val v0 = c.send(HttpMethod.Get, "/v1/changes?after=0", PHONE_TOKEN).body<Changes>().version
        // Nothing changes: the poll waits and returns the same version.
        assertEquals(v0, c.send(HttpMethod.Get, "/v1/changes?after=$v0&wait=1", PHONE_TOKEN).body<Changes>().version)
        coroutineScope {
            val waiting = async { c.send(HttpMethod.Get, "/v1/changes?after=$v0&wait=20", PHONE_TOKEN).body<Changes>().version }
            delay(300)
            val started = System.currentTimeMillis()
            c.send(HttpMethod.Post, "/v1/alarms", AGENT_TOKEN, NewAlarm("ya", inSeconds = 0))
            assertTrue(waiting.await() > v0)
            assertTrue(System.currentTimeMillis() - started < 5_000)
        }
    }

    private fun jpeg(w: Int, h: Int): ByteArray {
        val img = java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB)
        for (y in 0 until h) for (x in 0 until w) img.setRGB(x, y, (x * 255 / w shl 16) or (y * 255 / h shl 8) or 0x80)
        return java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(img, "jpg", it) }.toByteArray()
    }

    private suspend fun HttpClient.upload(path: String, token: String, bytes: ByteArray, name: String): HttpResponse =
        post(path) {
            bearerAuth(token)
            header(FILENAME_HEADER, name.encodeURLParameter())
            contentType(ContentType.Image.JPEG)
            setBody(bytes)
        }

    @Test
    fun photoOnAMacTaskIsCompiledStoredListedServedAndDeleted() = testApplication {
        val env = setUp()
        val c = env.client
        val task = c.get("/v1/sources/mac/tasks") { bearerAuth(PHONE_TOKEN) }.body<List<TaskItem>>().first()
        val path = "/v1/sources/mac/tasks/${task.id.encodeURLPathPart()}"

        val res = c.upload("$path/attachments", PHONE_TOKEN, jpeg(3000, 2000), "pizarrón del sprint.jpeg")
        assertEquals(HttpStatusCode.OK, res.status)
        val att = res.body<TaskAttachment>()
        assertEquals("pizarrón del sprint.jpg", att.filename)
        assertEquals(2560 to 1707, att.width to att.height)
        assertEquals(dbImageUrl(SourceKind.MAC, att.id), att.url)

        val listed = c.get("/v1/sources/mac/tasks") { bearerAuth(AGENT_TOKEN) }.body<List<TaskItem>>().first { it.id == task.id }
        assertEquals(listOf(att.id), listed.attachments.map { it.id })

        val full = c.get("/v1/sources/mac/attachments/${att.id}") { bearerAuth(PHONE_TOKEN) }
        assertEquals(ContentType.Image.JPEG, full.contentType()?.withoutParameters())
        assertEquals(att.size, full.body<ByteArray>().size.toLong())
        val thumb = c.get("/v1/sources/mac/attachments/${att.id}?thumb=true") { bearerAuth(PHONE_TOKEN) }.body<ByteArray>()
        assertTrue(thumb.size < att.size)

        assertEquals(HttpStatusCode.NoContent, c.send(HttpMethod.Delete, "$path/attachments/${att.id}", PHONE_TOKEN).status)
        val after = c.get("/v1/sources/mac/tasks") { bearerAuth(PHONE_TOKEN) }.body<List<TaskItem>>().first { it.id == task.id }
        assertTrue(after.attachments.isEmpty())
        assertEquals(HttpStatusCode.BadRequest, c.get("/v1/sources/mac/attachments/${att.id}") { bearerAuth(PHONE_TOKEN) }.status)
    }

    @Test
    fun deletingATaskDeletesItsPhotos() = testApplication {
        val c = setUp().client
        val task = c.get("/v1/sources/mac/tasks") { bearerAuth(PHONE_TOKEN) }.body<List<TaskItem>>().first()
        val path = "/v1/sources/mac/tasks/${task.id.encodeURLPathPart()}"
        val att = c.upload("$path/attachments", AGENT_TOKEN, jpeg(400, 300), "a.jpg").body<TaskAttachment>()
        c.send(HttpMethod.Delete, path, PHONE_TOKEN)
        assertEquals(HttpStatusCode.BadRequest, c.get("/v1/sources/mac/attachments/${att.id}") { bearerAuth(PHONE_TOKEN) }.status)
    }

    @Test
    fun compileEndpointServesThePhoneAndRejectsJunk() = testApplication {
        val c = setUp().client
        val dto = c.upload("/v1/images/compile", PHONE_TOKEN, jpeg(800, 600), "nota.jpg").body<CompiledImageDto>()
        assertEquals(ImageSpec.JPEG, dto.mime)
        assertEquals(800 to 600, dto.width to dto.height)
        assertTrue(dto.thumb.isNotEmpty())
        val junk = c.upload("/v1/images/compile", PHONE_TOKEN, "hola".toByteArray(), "x.jpg")
        assertEquals(HttpStatusCode.BadRequest, junk.status)
        assertEquals(HttpStatusCode.Unauthorized, c.post("/v1/images/compile") { setBody(jpeg(10, 10)) }.status)
    }

    @Test
    fun jiraSourceSaysItKeepsNoPhotos() = testApplication {
        val c = setUp().client
        val res = c.upload("/v1/sources/jira/tasks/SCRUM-1/attachments", PHONE_TOKEN, jpeg(10, 10), "a.jpg")
        assertEquals(HttpStatusCode.BadRequest, res.status)
    }

    @Test
    fun phonePhotosAreMirroredOnSyncServedToAgentsAndDroppedWhenDeleted() = testApplication {
        val env = setUp()
        val c = env.client
        val phoneAudit = AuditLog(env.phoneDb, "phone", Dispatchers.IO)
        val phone = SqlTaskSource(env.phoneDb, SourceKind.PHONE, Dispatchers.IO, listOf(NewTask("Con foto")), compiler = JvmImageCompiler())
        val sync = PhoneSync(c, MacConfig("http://localhost", PHONE_TOKEN), phone, phoneAudit)
        val task = phone.list().single()
        val photo = phone.attach(task.id, ImageUpload("foto.jpg", "image/jpeg", jpeg(64, 48)))
        val stored = phone.image(photo.id, thumb = false).bytes

        // Before the phone syncs, the hub knows nothing about the photo.
        assertEquals(HttpStatusCode.BadRequest, c.send(HttpMethod.Get, "/v1/sources/phone/attachments/${photo.id}", AGENT_TOKEN).status)

        sync.sync()
        val mirrored: List<TaskItem> = c.send(HttpMethod.Get, "/v1/sources/phone/tasks", AGENT_TOKEN).body()
        val listed = mirrored.single().attachments.single()
        assertEquals(photo.id, listed.id)
        assertEquals(64, listed.width)
        val served = c.send(HttpMethod.Get, "/v1/sources/phone/attachments/${photo.id}", AGENT_TOKEN)
        assertEquals(HttpStatusCode.OK, served.status)
        assertEquals("image/jpeg", served.contentType()?.withoutParameters()?.toString())
        assertTrue(stored.contentEquals(served.body<ByteArray>()))

        // A second sync uploads nothing new.
        val again = c.send(HttpMethod.Post, "/v1/phone/sync", PHONE_TOKEN, PhoneSyncRequest(emptyList(), phone.list()))
        assertEquals(PhoneSyncResponse(emptyList()), again.body<PhoneSyncResponse>())

        // Only the phone uploads photos, and only ones the hub expects.
        val agentPut = c.put("/v1/phone/photos/${photo.id}") { bearerAuth(AGENT_TOKEN); contentType(ContentType.Image.JPEG); setBody(stored) }
        assertEquals(HttpStatusCode.Forbidden, agentPut.status)
        val unknown = c.put("/v1/phone/photos/not-announced") { bearerAuth(PHONE_TOKEN); contentType(ContentType.Image.JPEG); setBody(stored) }
        assertEquals(HttpStatusCode.BadRequest, unknown.status)

        phone.detach(task.id, photo.id)
        sync.sync()
        assertEquals(HttpStatusCode.BadRequest, c.send(HttpMethod.Get, "/v1/sources/phone/attachments/${photo.id}", AGENT_TOKEN).status)
        assertTrue(c.send(HttpMethod.Get, "/v1/sources/phone/tasks", AGENT_TOKEN).body<List<TaskItem>>().single().attachments.isEmpty())
    }

    @Test
    fun phoneMailLogIsArchivedOnceAndAuditedWithoutItsBody() = testApplication {
        val c = setUp().client
        val r = MailRecord("m1", 10, "yo@example.com", listOf("ana@example.com"), emptyList(), "Reunión", "Cuerpo-secreto-del-correo")
        assertEquals(MailLogAccepted(1), c.send(HttpMethod.Post, "/v1/mail/log", PHONE_TOKEN, listOf(r)).body<MailLogAccepted>())
        // A retry after a lost response stores nothing new.
        assertEquals(MailLogAccepted(0), c.send(HttpMethod.Post, "/v1/mail/log", PHONE_TOKEN, listOf(r)).body<MailLogAccepted>())
        assertEquals(HttpStatusCode.Forbidden, c.send(HttpMethod.Post, "/v1/mail/log", AGENT_TOKEN, listOf(r)).status)
        assertEquals(HttpStatusCode.BadRequest, c.send(HttpMethod.Post, "/v1/mail/log", PHONE_TOKEN, listOf(r.copy(id = "m2", to = emptyList()))).status)

        assertEquals(listOf(r), c.send(HttpMethod.Get, "/v1/mail/log", AGENT_TOKEN).body<List<MailRecord>>())
        val log: List<AuditEntry> = c.send(HttpMethod.Get, "/v1/audit", AGENT_TOKEN).body()
        assertEquals(2, log.count { it.source == "MAIL" && it.action == "sent" })
        assertTrue(log.none { (it.detail.orEmpty() + it.target.orEmpty()).contains("Cuerpo-secreto") })
    }

    @Test
    fun mailKeysGoOnlyToThePhoneAndOnlyWhenConfigured() = testApplication {
        val keys = MailSecrets("https://x", "claude-haiku-5-5", "haiku-key-value", "tenant", "client", "client-secret-value", "yo@example.com")
        val c = setUp(mailKeys = { keys }).client
        assertEquals(keys, c.send(HttpMethod.Get, "/v1/mail/credentials", PHONE_TOKEN).body<MailSecrets>())
        assertEquals(HttpStatusCode.Forbidden, c.send(HttpMethod.Get, "/v1/mail/credentials", AGENT_TOKEN).status)
        val log: List<AuditEntry> = c.send(HttpMethod.Get, "/v1/audit", AGENT_TOKEN).body()
        assertTrue(log.any { it.action == "credentials" && it.actor == PHONE_APP })
        assertTrue(log.none { (it.detail.orEmpty() + it.target.orEmpty() + it.error.orEmpty()).let { t -> "haiku-key-value" in t || "client-secret-value" in t } })
    }

    @Test
    fun mailKeysAreRefusedWhenTheMacHasNoMailConfigured() = testApplication {
        val c = setUp().client
        assertEquals(HttpStatusCode.BadRequest, c.send(HttpMethod.Get, "/v1/mail/credentials", PHONE_TOKEN).status)
    }

    @Test
    fun mailboxQuestionsGoOnlyFromThePhoneAndTheAuditKeepsNoContent() = testApplication {
        val asked = mutableListOf<String>()
        val c = setUp(mailbox = { q -> asked += q; if ("falla" in q) throw TaskSourceException("sin sesión") else "Ana <ana@example.com>: contenido-del-correo" }).client
        val ok = c.send(HttpMethod.Post, "/v1/mail/mailbox", PHONE_TOKEN, MailboxQuestion("¿quién es pregunta-privada?"))
        assertEquals("Ana <ana@example.com>: contenido-del-correo", ok.body<MailboxAnswer>().answer)
        assertEquals(HttpStatusCode.Forbidden, c.send(HttpMethod.Post, "/v1/mail/mailbox", AGENT_TOKEN, MailboxQuestion("x")).status)
        assertEquals(HttpStatusCode.BadGateway, c.send(HttpMethod.Post, "/v1/mail/mailbox", PHONE_TOKEN, MailboxQuestion("falla")).status)
        assertEquals(HttpStatusCode.BadRequest, c.send(HttpMethod.Post, "/v1/mail/mailbox", PHONE_TOKEN, MailboxQuestion(" ")).status)
        assertEquals(2, asked.size)
        val log: List<AuditEntry> = c.send(HttpMethod.Get, "/v1/audit", AGENT_TOKEN).body()
        assertEquals(2, log.count { it.action == "mailbox_query" })
        assertTrue(log.none { (it.detail.orEmpty() + it.target.orEmpty()).let { t -> "privada" in t || "contenido" in t } })
    }

    @Test
    fun mcpServerNamesBecomeDisallowPatterns() {
        assertEquals("mcp__claude_ai_Microsoft_365", ClaudeMailbox.serverPattern("claude.ai Microsoft 365: https://x - ✓ Connected"))
        assertEquals("mcp__plugin_vercel_vercel", ClaudeMailbox.serverPattern("plugin:vercel:vercel: https://x (HTTP) - ✓ Connected"))
        assertEquals("mcp__meta-ads", ClaudeMailbox.serverPattern("meta-ads: npx meta-ads - ✓ Connected"))
        assertEquals(null, ClaudeMailbox.serverPattern("Checking MCP server health…"))
    }
}
