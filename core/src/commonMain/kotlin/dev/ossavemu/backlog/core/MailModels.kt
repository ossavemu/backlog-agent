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

/*
 * Mail from the phone, with the Mac off: Haiku (an Azure AI Foundry deployment, Anthropic Messages
 * API) drafts the email in a chat, Microsoft Graph sends it as the user. Nothing leaves without the
 * user tapping Enviar. Each sent email is written to the phone first and synced to the hub later.
 */

/** What the phone needs to draft and send mail. Kept encrypted behind the fingerprint; never logged. */
@Serializable
data class MailSecrets(
    val haikuEndpoint: String,
    val haikuDeployment: String,
    val haikuKey: String,
    val tenantId: String,
    val clientId: String,
    val clientSecret: String,
    val from: String,
) {
    override fun toString() = "MailSecrets(from=$from, deployment=$haikuDeployment, keys redacted)"
}

@Serializable
data class Recipient(val email: String, val name: String = "")

/** A proposed email. Haiku fills it; the user sends or discards it. */
@Serializable
data class MailDraft(
    val to: List<Recipient>,
    val cc: List<Recipient> = emptyList(),
    val subject: String,
    val body: String,
)

/** One sent email, as the phone keeps it and the hub archives it. */
@Serializable
data class MailRecord(
    val id: String,
    val at: Long,
    val from: String,
    val to: List<String>,
    val cc: List<String> = emptyList(),
    val subject: String,
    val body: String,
)

@Serializable
data class MailboxQuestion(val question: String)

@Serializable
data class MailboxAnswer(val answer: String)

const val MAILBOX_QUESTION_MAX = 2_000
internal const val MAILBOX_TIMEOUT_MILLIS = 150_000L

/** How many records a hub upload stored (already-known ids are skipped). */
@Serializable
data class MailLogAccepted(val stored: Int)

const val MAIL_SUBJECT_MAX = 300
const val MAIL_BODY_MAX = 20_000
const val MAIL_RECIPIENTS_MAX = 20

// ---------------------------------------------------------------------------------------------
// Anthropic Messages API, only the parts the chat uses.

@Serializable
data class ApiBlock(
    val type: String,
    val text: String? = null,
    val id: String? = null,
    val name: String? = null,
    val input: JsonObject? = null,
    @SerialName("tool_use_id") val toolUseId: String? = null,
    val content: String? = null,
    /** The bytes or text of a document or image block. */
    val source: ApiSource? = null,
    val title: String? = null,
) {
    companion object {
        fun text(t: String) = ApiBlock("text", text = t)
        fun toolResult(id: String, result: String) = ApiBlock("tool_result", toolUseId = id, content = result)
    }
}

@Serializable
data class ApiSource(val type: String, @SerialName("media_type") val mediaType: String, val data: String)

@Serializable
data class ApiMessage(val role: String, val content: List<ApiBlock>)

@Serializable
internal data class ApiResponse(val content: List<ApiBlock> = emptyList(), @SerialName("stop_reason") val stopReason: String? = null)

/** A tool call other than the draft: a search or a read, answered by [MailTools] before anything is shown. */
class ToolCall(val id: String, val name: String, val input: JsonObject)

/** One Haiku turn: what it says, the draft it proposes (with the call to answer later), and other tool calls. */
class HaikuTurn(
    val text: String,
    val draft: MailDraft?,
    val toolUseId: String?,
    val assistant: ApiMessage,
    val calls: List<ToolCall> = emptyList(),
)

internal val MailJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}

const val DRAFT_TOOL = "draft_email"
const val FIND_TOOL = "find_contact"
const val SEARCH_TOOL = "search_mail"
internal const val HAIKU_MAX_TOKENS = 1_500
internal const val HAIKU_TIMEOUT_MILLIS = 60_000L

/** The chat's model. Raw HTTP: Kotlin Multiplatform has no Anthropic SDK, and Foundry takes Bearer keys. */
fun interface MailBrain {
    suspend fun turn(system: String, history: List<ApiMessage>): HaikuTurn
}

/** Runs the mailbox tools Haiku calls and returns the result as text (JSON) for the model. */
fun interface MailTools {
    suspend fun run(name: String, input: JsonObject): String
}

internal fun JsonObject.str(key: String): String = (get(key) as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
