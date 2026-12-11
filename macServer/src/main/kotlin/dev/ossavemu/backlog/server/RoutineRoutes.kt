package dev.ossavemu.backlog.server

import dev.ossavemu.backlog.core.NewRoutine
import dev.ossavemu.backlog.core.ROUTINE_NAME_MAX
import dev.ossavemu.backlog.core.ROUTINE_PROMPT_MAX
import dev.ossavemu.backlog.core.ReportInput
import dev.ossavemu.backlog.core.ReportKind
import dev.ossavemu.backlog.core.Routine
import dev.ossavemu.backlog.core.RoutinePatch
import dev.ossavemu.backlog.core.RoutineRun
import dev.ossavemu.backlog.core.RoutineSync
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
import kotlinx.coroutines.withContext

/*
 * Routines: the app (or the agent) edits the list; the session applies each version with its
 * cron tools and acknowledges it (/sync). Deleted routines stay visible to the agent, flagged,
 * until the session acknowledges the delete; then they are purged.
 */
internal fun Route.routineRoutes(hub: Hub) {
    val q = hub.hubDb.hubQueries

    suspend fun load(id: String): Routine =
        withContext(hub.io) { q.routineById(id).executeAsOneOrNull()?.toRoutine() } ?: throw UnknownSource("No existe la rutina $id")

    get {
        val withDeleted = call.request.queryParameters["deleted"] == "true"
        call.respond(withContext(hub.io) { q.routineAll(withDeleted.toLong()).executeAsList().map { it.toRoutine() } })
    }
    post {
        val input = call.receive<NewRoutine>()
        validate(input.name, input.schedule, input.prompt)
        val id = newTaskId()
        val now = System.currentTimeMillis()
        withContext(hub.io) {
            q.routineInsert(id, input.name.trim(), normalize(input.schedule), input.prompt.trim(), input.enabled.toLong(), call.caller(), now, now)
        }
        hub.audit.asActor(call.caller()).record("HUB", "routine_create", id, "schedule=${normalize(input.schedule)}")
        hub.bump()
        call.respond(HttpStatusCode.Created, load(id))
    }
    post("/{id}") {
        val id = call.id()
        val patch = call.receive<RoutinePatch>()
        val current = load(id)
        if (current.deleted) throw TaskSourceException("La rutina $id ya fue eliminada")
        val next = current.copy(
            name = patch.name?.trim() ?: current.name,
            schedule = patch.schedule?.let(::normalize) ?: current.schedule,
            prompt = patch.prompt?.trim() ?: current.prompt,
            enabled = patch.enabled ?: current.enabled,
        )
        validate(next.name, next.schedule, next.prompt)
        withContext(hub.io) { q.routineUpdate(next.name, next.schedule, next.prompt, next.enabled.toLong(), System.currentTimeMillis(), id) }
        val changed = listOfNotNull(
            "name".takeIf { patch.name != null }, "schedule".takeIf { patch.schedule != null },
            "prompt".takeIf { patch.prompt != null }, "enabled=${patch.enabled}".takeIf { patch.enabled != null },
        )
        hub.audit.asActor(call.caller()).record("HUB", "routine_update", id, "changed=${changed.joinToString()}")
        hub.bump()
        call.respond(load(id))
    }
    delete("/{id}") {
        val id = call.id()
        load(id)
        withContext(hub.io) { q.routineSoftDelete(System.currentTimeMillis(), id) }
        hub.audit.asActor(call.caller()).record("HUB", "routine_delete", id)
        hub.bump()
        call.respond(HttpStatusCode.NoContent)
    }
    post("/{id}/sync") {
        call.requireCaller(AGENT)
        val id = call.id()
        val body = call.receive<RoutineSync>()
        val current = load(id)
        if (body.version > current.version) throw TaskSourceException("La versión ${body.version} no existe (la actual es ${current.version})")
        withContext(hub.io) {
            hub.hubDb.transaction {
                q.routineSync(body.version, body.cronId, id)
                q.routinePurge(id)
            }
        }
        hub.audit.asActor(call.caller()).record("HUB", "routine_sync", id, "version=${body.version}")
        hub.bump()
        call.respond(HttpStatusCode.NoContent)
    }
    post("/{id}/runs") {
        call.requireCaller(AGENT)
        val id = call.id()
        val run = call.receive<RoutineRun>()
        val routine = load(id)
        val summary = run.summary.trim()
        if (summary.isEmpty()) throw TaskSourceException("El resumen de la ejecución no puede estar vacío")
        withContext(hub.io) { q.routineRun(System.currentTimeMillis(), run.ok.toLong(), summary.take(ROUTINE_PROMPT_MAX), id) }
        val report = hub.saveReport(
            call.caller(),
            ReportInput(
                kind = if (run.ok) ReportKind.DONE else ReportKind.BLOCKED,
                title = "Rutina «${routine.name}»: " + if (run.ok) "lista" else "falló",
                body = summary,
                source = "routine",
                taskId = id,
            ),
        )
        call.respond(HttpStatusCode.Created, report)
    }
}

private fun Boolean.toLong(): Long = if (this) 1L else 0L

private fun normalize(schedule: String) = schedule.trim().split(Regex("""\s+""")).joinToString(" ")

private fun validate(name: String, schedule: String, prompt: String) {
    val n = name.trim()
    if (n.isEmpty() || n.length > ROUTINE_NAME_MAX) throw TaskSourceException("El nombre de la rutina debe tener entre 1 y $ROUTINE_NAME_MAX caracteres")
    cronProblem(schedule)?.let { throw TaskSourceException(it) }
    val p = prompt.trim()
    if (p.isEmpty() || p.length > ROUTINE_PROMPT_MAX) throw TaskSourceException("La instrucción de la rutina debe tener entre 1 y $ROUTINE_PROMPT_MAX caracteres")
}

private fun dev.ossavemu.backlog.hub.Routine.toRoutine() = Routine(
    id = id,
    name = name,
    schedule = schedule,
    prompt = prompt,
    enabled = enabled != 0L,
    createdBy = created_by,
    createdAt = created_at,
    updatedAt = updated_at,
    version = version,
    syncedVersion = synced_version,
    cronId = cron_id,
    deleted = deleted != 0L,
    lastRunAt = last_run_at,
    lastRunOk = last_run_ok?.let { it != 0L },
    lastRunSummary = last_run_summary,
)
