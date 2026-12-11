package dev.ossavemu.backlog.core

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.timeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.Parameters
import io.ktor.http.contentType
import io.ktor.http.encodeURLPathPart
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.time.Clock

private val EMAIL = Regex("""^[^@\s<>,;]+@[^@\s<>,;]+\.[^@\s<>,;]+$""")

/** Why a draft cannot be sent as is, or null when it can. */
fun draftProblem(d: MailDraft): String? = when {
    d.to.isEmpty() -> "Falta el destinatario"
    d.to.size + d.cc.size > MAIL_RECIPIENTS_MAX -> "Demasiados destinatarios"
    (d.to + d.cc).any { !EMAIL.matches(it.email.trim()) } -> "Hay una dirección inválida: ${(d.to + d.cc).first { !EMAIL.matches(it.email.trim()) }.email}"
    d.subject.isBlank() -> "Falta el asunto"
    d.subject.length > MAIL_SUBJECT_MAX -> "El asunto es demasiado largo"
    d.body.isBlank() -> "El correo está vacío"
    d.body.length > MAIL_BODY_MAX -> "El correo es demasiado largo"
    else -> null
}

// ---------------------------------------------------------------------------------------------
// Hub side of the log, and the one-time key hand-off.

class MailHubClient(private val http: HttpClient, private val config: MacConfig) {
    private val base = config.baseUrl.trimEnd('/')

    /** Uploads sent emails; the hub stores each id once. */
    suspend fun upload(records: List<MailRecord>): Int {
        if (!config.isComplete) throw TaskSourceException("Falta el token del celular en Ajustes, o el Mac no está en tu Wi-Fi")
        return http.post("$base/v1/mail/log") {
            bearerAuth(config.token)
            contentType(ContentType.Application.Json)
            setBody(records)
        }.ensureOk("Guardar el registro de correos en el Mac").body<MailLogAccepted>().stored
    }

    /**
     * Asks the Mac to read the user's Outlook (Claude Code with their own Microsoft 365 session).
     * Any failure to reach the hub is [MacUnavailable], so the chat can say the Mac is off.
     */
    suspend fun ask(question: String): String {
        if (!config.isComplete) throw MacUnavailable("Falta configurar el Mac en Ajustes.")
        val res = try {
            http.post("$base/v1/mail/mailbox") {
                bearerAuth(config.token)
                contentType(ContentType.Application.Json)
                setBody(MailboxQuestion(question))
                // OkHttp otherwise gives up reading after 10 s, long before Claude Code on the Mac answers.
                timeout { requestTimeoutMillis = MAILBOX_TIMEOUT_MILLIS; socketTimeoutMillis = MAILBOX_TIMEOUT_MILLIS }
            }
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw MacUnavailable("No hay conexión con el Mac.", e)
        }
        if (res.status.value >= 500) throw MacUnavailable("El Mac no pudo consultar el correo (${res.status.value}).")
        return res.ensureOk("Consultar el correo en el Mac").body<MailboxAnswer>().answer
    }

    /** Fetches the mail keys from the Mac's Key Vault, once, to store them behind the fingerprint. */
    suspend fun credentials(): MailSecrets {
        if (!config.isComplete) throw TaskSourceException("Falta el token del celular en Ajustes, o el Mac no está en tu Wi-Fi")
        return http.get("$base/v1/mail/credentials") { bearerAuth(config.token) }.ensureOk("Traer las llaves de correo del Mac").body()
    }
}
