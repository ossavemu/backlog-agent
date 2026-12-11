package dev.ossavemu.backlog.core

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.timeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.Serializable

/*
 * Alarms are notifications the phone fires by itself: once at a moment, or on a cron. Anyone with
 * a token can schedule one (the remote Claude session, or the app); the hub keeps the queue and
 * computes the next occurrences; the phone schedules them with the OS so they ring even when the
 * Mac sleeps, and acknowledges each firing.
 */

@Serializable
data class Alarm(
    val id: String,
    val title: String,
    val body: String = "",
    /** One-shot: the moment, in epoch millis. Null for recurring alarms. */
    val at: Long? = null,
    /** Recurring: five-field cron in the Mac's local time. Null for one-shot alarms. */
    val schedule: String? = null,
    /** Ring for [RING_MILLIS] with the alarm sound, not just a notification. */
    val ring: Boolean = true,
    val createdBy: String,
    val createdAt: Long,
    val lastFiredAt: Long? = null,
    val firedCount: Long = 0,
    /** The next few moments this alarm fires, soonest first; empty when it never will again. */
    val upcoming: List<Long> = emptyList(),
) {
    val recurring: Boolean get() = schedule != null
}

/**
 * Body of POST /v1/alarms. Give exactly one of [at] (epoch millis), [inSeconds] (from now) or
 * [schedule] (cron, recurring).
 */
@Serializable
data class NewAlarm(
    val title: String,
    val body: String = "",
    val at: Long? = null,
    val inSeconds: Long? = null,
    val schedule: String? = null,
    val ring: Boolean = true,
)

/** The phone tells the hub an occurrence went off. */
@Serializable
data class AlarmFired(val at: Long)

/** How many alarms a clear removed. */
@Serializable
data class Cleared(val removed: Int)

/** Hub-wide change counter; a long poll returns as soon as it moves past what the phone has. */
@Serializable
data class Changes(val version: Long)

const val RING_MILLIS = 5_000L
const val ALARM_TITLE_MAX = 120
const val ALARM_BODY_MAX = 1_000
const val ALARM_MAX_DELAY_SECONDS = 366L * 24 * 3600

/** What the hub can do with alarms; [AlarmClient] in the app, a fake in tests. */
interface AlarmApi {
    suspend fun list(): List<Alarm>
    suspend fun create(a: NewAlarm): Alarm
    suspend fun delete(id: String)
    suspend fun clear(): Int
}

class AlarmClient(private val http: HttpClient, private val config: MacConfig) : AlarmApi {
    private val base = config.baseUrl.trimEnd('/')

    private fun check() {
        if (!config.isComplete) throw TaskSourceException("Falta el token del celular en Ajustes, o el Mac no está en tu Wi-Fi")
    }

    override suspend fun list(): List<Alarm> {
        check()
        return http.get("$base/v1/alarms") { bearerAuth(config.token) }.ensureOk("Leer los avisos").body()
    }

    override suspend fun create(a: NewAlarm): Alarm {
        check()
        return http.post("$base/v1/alarms") {
            bearerAuth(config.token)
            contentType(ContentType.Application.Json)
            setBody(a)
        }.ensureOk("Programar el aviso").body()
    }

    override suspend fun delete(id: String) {
        check()
        http.delete("$base/v1/alarms/$id") { bearerAuth(config.token) }.ensureOk("Borrar el aviso")
    }

    override suspend fun clear(): Int {
        check()
        return http.delete("$base/v1/alarms") { bearerAuth(config.token) }.ensureOk("Vaciar la cola de avisos").body<Cleared>().removed
    }

    suspend fun fired(id: String, at: Long) {
        check()
        http.post("$base/v1/alarms/$id/fired") {
            bearerAuth(config.token)
            contentType(ContentType.Application.Json)
            setBody(AlarmFired(at))
        }.ensureOk("Confirmar el aviso")
    }

    /** Waits up to [waitSeconds] for the hub to change past [after]; returns the current version. */
    suspend fun changes(after: Long, waitSeconds: Int = 25): Long {
        check()
        return http.get("$base/v1/changes") {
            bearerAuth(config.token)
            parameter("after", after)
            parameter("wait", waitSeconds)
            // The hub holds the request open: the read timeout (OkHttp's default is 10 s) must outlast the wait.
            timeout {
                requestTimeoutMillis = (waitSeconds + 10) * 1000L
                socketTimeoutMillis = (waitSeconds + 10) * 1000L
            }
        }.ensureOk("Escuchar al hub").body<Changes>().version
    }
}
