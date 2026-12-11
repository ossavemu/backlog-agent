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

// ---------------------------------------------------------------------------------------------
// Sending through Microsoft Graph, app-only (client credentials), as the configured mailbox.

fun interface MailSender {
    suspend fun send(draft: MailDraft, attachments: List<MailFile>)
}

@Serializable
private data class TokenResponse(@SerialName("access_token") val accessToken: String, @SerialName("expires_in") val expiresIn: Long = 3_600)

/** App-only Microsoft Graph token for the mail app, cached until shortly before it expires. */
class GraphAuth(
    private val http: HttpClient,
    private val secrets: () -> MailSecrets,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private var token: String? = null
    private var tokenUntil = 0L

    suspend fun token(): String {
        val s = secrets()
        token?.takeIf { now() < tokenUntil }?.let { return it }
        val res: TokenResponse = http.submitForm(
            "https://login.microsoftonline.com/${s.tenantId.encodeURLPathPart()}/oauth2/v2.0/token",
            Parameters.build {
                append("client_id", s.clientId)
                append("client_secret", s.clientSecret)
                append("scope", "https://graph.microsoft.com/.default")
                append("grant_type", "client_credentials")
            },
        ).ensureOk("Pedir permiso a Microsoft").let { MailJson.decodeFromString(it.body<String>()) }
        token = res.accessToken
        tokenUntil = now() + (res.expiresIn - 120).coerceAtLeast(60) * 1000
        return res.accessToken
    }

    /** Forget the cached token, e.g. when the keys are locked away. */
    fun clear() {
        token = null
        tokenUntil = 0
    }
}

class GraphMailer(
    private val http: HttpClient,
    private val auth: GraphAuth,
    private val secrets: () -> MailSecrets,
) : MailSender {

    override suspend fun send(draft: MailDraft, attachments: List<MailFile>) {
        val s = secrets()
        val message = buildJsonObject {
            putJsonObject("message") {
                put("subject", draft.subject)
                putJsonObject("body") {
                    put("contentType", "Text")
                    put("content", draft.body)
                }
                put("toRecipients", addresses(draft.to))
                put("ccRecipients", addresses(draft.cc))
                if (attachments.isNotEmpty()) {
                    put(
                        "attachments",
                        kotlinx.serialization.json.buildJsonArray {
                            attachments.forEach { f ->
                                add(
                                    buildJsonObject {
                                        put("@odata.type", "#microsoft.graph.fileAttachment")
                                        put("name", f.name)
                                        put("contentType", f.mime)
                                        put("contentBytes", kotlin.io.encoding.Base64.encode(f.bytes))
                                    },
                                )
                            }
                        },
                    )
                }
            }
            put("saveToSentItems", true)
        }
        http.post("https://graph.microsoft.com/v1.0/users/${s.from.encodeURLPathPart()}/sendMail") {
            bearerAuth(auth.token())
            contentType(ContentType.Application.Json)
            setBody(message.toString())
        }.ensureOk("Enviar el correo")
    }

    private fun addresses(list: List<Recipient>) = kotlinx.serialization.json.buildJsonArray {
        list.forEach { r ->
            add(
                buildJsonObject {
                    putJsonObject("emailAddress") {
                        put("address", r.email)
                        if (r.name.isNotBlank()) put("name", r.name)
                    }
                },
            )
        }
    }
}

/** One person a search found, and where. */
@Serializable
data class FoundContact(val name: String, val email: String, val source: String, val role: String? = null)

/** What a search found in the directory, plus what the Mac found in the correspondence (or why it could not). */
@Serializable
data class ContactSearch(val found: List<FoundContact>, val correspondence: String? = null, val unavailable: List<String> = emptyList())

private const val FIND_MAX = 8

/** The organization directory through Graph, with the app's own permission (works with the Mac off). */
class GraphDirectory(private val http: HttpClient, private val auth: GraphAuth, private val secrets: () -> MailSecrets) {
    suspend fun find(query: String): List<FoundContact> {
        val q = query.trim().replace("\"", "").replace("'", "")
        if (q.length < 2) return emptyList()
        val mine = secrets().from.lowercase()
        return http.get("https://graph.microsoft.com/v1.0/users") {
            bearerAuth(auth.token())
            header("ConsistencyLevel", "eventual")
            url.parameters.append("\$search", "\"displayName:$q\" OR \"mail:$q\" OR \"jobTitle:$q\"")
            url.parameters.append("\$select", "displayName,mail,jobTitle")
            url.parameters.append("\$top", "5")
        }.ensureOk("Buscar en el directorio").let { MailJson.decodeFromString<GraphUsers>(it.body<String>()) }
            .value.mapNotNull { u -> u.mail?.let { FoundContact(u.displayName.orEmpty(), it, "directorio", u.jobTitle?.takeIf { t -> t.isNotBlank() }) } }
            .filter { it.email.lowercase() != mine }.take(FIND_MAX)
    }
}

/** Raised when the Mac (and so the mailbox) cannot be reached; the chat says so and goes on without it. */
class MacUnavailable(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Haiku's mailbox tools. The directory is searched from the phone; the correspondence is read on the
 * Mac, where Claude Code queries Outlook with the user's own Microsoft 365 session ([ask]). With the
 * Mac off, the tools answer that, and the agent works from the directory and the known contacts.
 */
class MailboxTools(
    private val directory: GraphDirectory,
    private val ask: suspend (String) -> String,
) : MailTools {
    override suspend fun run(name: String, input: JsonObject): String = when (name) {
        FIND_TOOL -> MailJson.encodeToString(ContactSearch.serializer(), find(input.str("query")))
        SEARCH_TOOL -> try {
            ask(input.str("question"))
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: MacUnavailable) {
            "$MAC_OFF ${e.message}"
        }
        else -> "Herramienta desconocida: $name"
    }

    private suspend fun find(query: String): ContactSearch {
        val unavailable = mutableListOf<String>()
        val found = try {
            directory.find(query)
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            unavailable += "directorio"
            emptyList()
        }
        if (found.isNotEmpty()) return ContactSearch(found, unavailable = unavailable)
        // Not in the directory: look among the people the user has written with.
        val correspondence = try {
            ask("Busca en mi correo personas que coincidan con «${query.take(80)}» entre remitentes y destinatarios de mis correos recientes. Responde solo una lista de «Nombre <correo>», máximo 5, o «ninguno».")
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: MacUnavailable) {
            unavailable += "correspondencia (el Mac no está disponible)"
            null
        }
        return ContactSearch(found, correspondence, unavailable)
    }
}

/** What a tool answers when the Mac is off. */
const val MAC_OFF = "El Mac no está disponible, así que no puedo revisar tus correos ahora."

@Serializable
private data class GraphUser(val displayName: String? = null, val mail: String? = null, val jobTitle: String? = null)

@Serializable
private data class GraphUsers(val value: List<GraphUser> = emptyList())

