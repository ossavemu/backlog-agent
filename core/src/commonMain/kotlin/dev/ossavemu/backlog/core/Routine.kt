package dev.ossavemu.backlog.core

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.Serializable

/*
 * A routine is a cron that lives in the remote Claude Code session. The hub keeps the list;
 * the app edits it; the session's own poller (set up by the backlog-hub skill) applies each
 * change with its cron tools and acknowledges the version it applied. Runs come back as reports.
 */

@Serializable
data class Routine(
    val id: String,
    val name: String,
    /** Five-field cron in the Mac's local time: minute hour day-of-month month day-of-week. */
    val schedule: String,
    val prompt: String,
    val enabled: Boolean,
    val createdBy: String,
    val createdAt: Long,
    val updatedAt: Long,
    /** Bumped on every change; the session acknowledges the version it applied. */
    val version: Long,
    val syncedVersion: Long = 0,
    val cronId: String? = null,
    val deleted: Boolean = false,
    val lastRunAt: Long? = null,
    val lastRunOk: Boolean? = null,
    val lastRunSummary: String? = null,
) {
    /** True once the session has applied the current version. */
    val inSession: Boolean get() = syncedVersion >= version
}

@Serializable
data class NewRoutine(val name: String, val schedule: String, val prompt: String, val enabled: Boolean = true)

/** Partial update: only the fields that are set change. */
@Serializable
data class RoutinePatch(
    val name: String? = null,
    val schedule: String? = null,
    val prompt: String? = null,
    val enabled: Boolean? = null,
)

/** Sent by the session after it applied [version]; [cronId] is the id its cron tool returned. */
@Serializable
data class RoutineSync(val version: Long, val cronId: String? = null)

/** Sent by the session after each run. Becomes a report, so it reaches the phone. */
@Serializable
data class RoutineRun(val ok: Boolean, val summary: String)

/** When the session's poller last checked in. Older than [SESSION_STALE_MILLIS] means no live session. */
@Serializable
data class SessionInfo(val lastSeenAt: Long? = null)

const val SESSION_STALE_MILLIS = 12 * 60 * 1000L

const val ROUTINE_NAME_MAX = 80
const val ROUTINE_PROMPT_MAX = 4_000

private val CRON_FIELD = Regex("""^(\*|\d{1,2}(-\d{1,2})?)(/\d{1,2})?(,(\*|\d{1,2}(-\d{1,2})?)(/\d{1,2})?)*$""")
private val CRON_RANGES = listOf(0..59, 0..23, 1..31, 1..12, 0..7)

/** Returns why [schedule] is not a valid five-field cron, or null when it is. */
fun cronProblem(schedule: String): String? {
    val fields = schedule.trim().split(Regex("""\s+"""))
    if (fields.size != 5) return "El horario necesita 5 campos (minuto hora día mes día-de-semana)"
    fields.forEachIndexed { i, f ->
        if (!CRON_FIELD.matches(f)) return "Campo ${i + 1} del horario no es válido: $f"
        val numbers = Regex("""\d+""").findAll(f.substringBefore('/')).map { it.value.toInt() }
        if (numbers.any { it !in CRON_RANGES[i] }) return "Campo ${i + 1} fuera de rango (${CRON_RANGES[i].first}-${CRON_RANGES[i].last}): $f"
    }
    return null
}

/** Spanish description of the common shapes; anything else is shown as the raw cron. */
fun describeCron(schedule: String): String {
    val f = schedule.trim().split(Regex("""\s+"""))
    if (f.size != 5) return schedule
    val (min, hour, dom, mon, dow) = f
    val at = if (min.all(Char::isDigit) && hour.all(Char::isDigit)) "${hour.padStart(2, '0')}:${min.padStart(2, '0')}" else null
    val days = mapOf("1-5" to "de lunes a viernes", "0" to "los domingos", "1" to "los lunes", "2" to "los martes",
        "3" to "los miércoles", "4" to "los jueves", "5" to "los viernes", "6" to "los sábados", "7" to "los domingos")
    return when {
        min.startsWith("*/") && hour == "*" && dom == "*" && mon == "*" && dow == "*" -> "Cada ${min.removePrefix("*/")} min"
        min.all(Char::isDigit) && hour == "*" && dom == "*" && mon == "*" && dow == "*" -> "Cada hora, al minuto $min"
        at != null && dom == "*" && mon == "*" && dow == "*" -> "Todos los días a las $at"
        at != null && dom == "*" && mon == "*" && dow in days -> "${days.getValue(dow).replaceFirstChar(Char::uppercase)} a las $at"
        else -> schedule
    }
}

/** The app's side of routines. */
class RoutineClient(private val http: HttpClient, private val config: MacConfig) : RoutineApi {
    private val base = config.baseUrl.trimEnd('/')

    private fun check() {
        if (!config.isComplete) throw TaskSourceException("Falta el token del celular en Ajustes, o el Mac no está en tu Wi-Fi")
    }

    override suspend fun list(): List<Routine> {
        check()
        return http.get("$base/v1/routines") { bearerAuth(config.token) }.ensureOk("Leer las rutinas").body()
    }

    override suspend fun create(r: NewRoutine): Routine {
        check()
        return http.post("$base/v1/routines") {
            bearerAuth(config.token)
            contentType(ContentType.Application.Json)
            setBody(r)
        }.ensureOk("Crear la rutina").body()
    }

    override suspend fun update(id: String, patch: RoutinePatch): Routine {
        check()
        return http.post("$base/v1/routines/$id") {
            bearerAuth(config.token)
            contentType(ContentType.Application.Json)
            setBody(patch)
        }.ensureOk("Cambiar la rutina").body()
    }

    override suspend fun session(): SessionInfo {
        check()
        return http.get("$base/v1/session") { bearerAuth(config.token) }.ensureOk("Leer la sesión").body()
    }

    override suspend fun delete(id: String) {
        check()
        http.delete("$base/v1/routines/$id") { bearerAuth(config.token) }.ensureOk("Eliminar la rutina")
    }
}
