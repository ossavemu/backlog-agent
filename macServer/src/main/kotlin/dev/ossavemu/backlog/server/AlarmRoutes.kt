package dev.ossavemu.backlog.server

import dev.ossavemu.backlog.core.ALARM_BODY_MAX
import dev.ossavemu.backlog.core.ALARM_MAX_DELAY_SECONDS
import dev.ossavemu.backlog.core.ALARM_TITLE_MAX
import dev.ossavemu.backlog.core.Alarm
import dev.ossavemu.backlog.core.AlarmFired
import dev.ossavemu.backlog.core.Changes
import dev.ossavemu.backlog.core.Cleared
import dev.ossavemu.backlog.core.NewAlarm
import dev.ossavemu.backlog.core.TaskSourceException
import dev.ossavemu.backlog.core.cronProblem
import dev.ossavemu.backlog.core.newTaskId
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant

/*
 * Alarms: anyone with a token schedules; the phone fires them and acknowledges each occurrence.
 * A one-shot alarm is removed when it fires; a recurring one keeps its cron.
 */
internal fun Route.alarmRoutes(hub: Hub) {
    val q = hub.hubDb.hubQueries

    suspend fun load(id: String): Alarm =
        withContext(hub.io) { q.alarmById(id).executeAsOneOrNull()?.toAlarm() } ?: throw UnknownSource("No existe el aviso $id")

    get { call.respond(withContext(hub.io) { q.alarmAll().executeAsList().map { it.toAlarm() } }) }

    post {
        val input = call.receive<NewAlarm>()
        val now = System.currentTimeMillis()
        val title = input.title.trim()
        if (title.isEmpty() || title.length > ALARM_TITLE_MAX) throw TaskSourceException("El título del aviso debe tener entre 1 y $ALARM_TITLE_MAX caracteres")
        if (input.body.length > ALARM_BODY_MAX) throw TaskSourceException("El texto del aviso supera $ALARM_BODY_MAX caracteres")
        val given = listOfNotNull(input.at, input.inSeconds, input.schedule).size
        if (given != 1) throw TaskSourceException("Indica exactamente uno: at (epoch ms), inSeconds o schedule (cron)")
        val inSeconds = input.inSeconds
        val requestedAt = input.at
        val at = when {
            inSeconds != null -> {
                if (inSeconds !in 0..ALARM_MAX_DELAY_SECONDS) throw TaskSourceException("inSeconds debe estar entre 0 y $ALARM_MAX_DELAY_SECONDS")
                now + inSeconds * 1000
            }
            requestedAt != null -> {
                if (requestedAt < now - 60_000) throw TaskSourceException("La hora del aviso ya pasó")
                requestedAt
            }
            else -> null
        }
        val schedule = input.schedule?.trim()?.split(Regex("""\s+"""))?.joinToString(" ")
        schedule?.let { cronProblem(it)?.let { msg -> throw TaskSourceException(msg) } }
        val id = newTaskId()
        withContext(hub.io) { q.alarmInsert(id, title, input.body.trim(), at, schedule, if (input.ring) 1L else 0L, call.caller(), now) }
        hub.audit.asActor(call.caller()).record("HUB", "alarm_create", id, if (schedule != null) "schedule=$schedule" else "at=$at")
        hub.bump()
        call.respond(HttpStatusCode.Created, load(id))
    }

    delete {
        val removed = withContext(hub.io) {
            hub.hubDb.transactionWithResult { q.alarmCount().executeAsOne().also { q.alarmClear() } }
        }
        hub.audit.asActor(call.caller()).record("HUB", "alarm_clear", detail = "removed=$removed")
        hub.bump()
        call.respond(Cleared(removed.toInt()))
    }

    delete("/{id}") {
        val id = call.id()
        load(id)
        withContext(hub.io) { q.alarmDelete(id) }
        hub.audit.asActor(call.caller()).record("HUB", "alarm_delete", id)
        hub.bump()
        call.respond(HttpStatusCode.NoContent)
    }

    post("/{id}/fired") {
        call.requireCaller(PHONE_APP)
        val id = call.id()
        val fired = call.receive<AlarmFired>()
        val alarm = load(id)
        withContext(hub.io) {
            if (alarm.recurring) q.alarmFired(fired.at, id) else q.alarmDelete(id)
        }
        hub.audit.asActor(call.caller()).record("HUB", "alarm_fired", id, "at=${fired.at}")
        hub.bump()
        call.respond(HttpStatusCode.NoContent)
    }
}

/** GET /v1/changes?after=N&wait=S: returns at once if the hub moved past N, else waits up to S seconds. */
internal fun Route.changeRoutes(hub: Hub) {
    get {
        val after = call.request.queryParameters["after"]?.toLongOrNull() ?: 0
        val wait = (call.request.queryParameters["wait"]?.toLongOrNull() ?: 0).coerceIn(0, 30)
        val version = withTimeoutOrNull(wait * 1000) { hub.changes.first { it > after } } ?: hub.changes.value
        call.respond(Changes(version))
    }
}

private fun dev.ossavemu.backlog.hub.Alarm.toAlarm(): Alarm {
    val cron = schedule
    val once = at_ms
    val upcoming = when {
        cron != null -> runCatching { CronClock(cron).next(Instant.now()).map { it.toEpochMilli() } }.getOrDefault(emptyList())
        once != null -> listOf(once)
        else -> emptyList()
    }
    return Alarm(
        id = id, title = title, body = body, at = at_ms, schedule = schedule, ring = ring != 0L,
        createdBy = created_by, createdAt = created_at, lastFiredAt = last_fired_at, firedCount = fired_count,
        upcoming = upcoming,
    )
}
