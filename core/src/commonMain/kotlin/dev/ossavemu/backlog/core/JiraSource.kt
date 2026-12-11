package dev.ossavemu.backlog.core

import io.ktor.http.Headers
import io.ktor.client.request.forms.submitFormWithBinaryData
import io.ktor.client.request.forms.formData
import io.ktor.client.plugins.timeout
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import kotlinx.serialization.Serializable
import kotlin.io.encoding.Base64
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

data class JiraConfig(
    val baseUrl: String,
    val email: String,
    val apiToken: String,
    val project: String,
    val jql: String,
) {
    val isComplete get() = baseUrl.isNotBlank() && email.isNotBlank() && apiToken.isNotBlank()
}

private val NOT_DONE = Regex("""statusCategory\s*(!=|not\s+in\s*\()\s*"?Done"?\s*\)?""", RegexOption.IGNORE_CASE)
private val ORDER_BY = Regex("""\s+ORDER\s+BY\s+.*$""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

/**
 * The finished counterpart of [jql]: its "not done" clause flipped to "done", or, when it has none,
 * the whole filter narrowed to done. Always newest first.
 */
fun doneJql(jql: String): String {
    val where = jql.replace(ORDER_BY, "").trim()
    val done = if (NOT_DONE.containsMatchIn(where)) where.replace(NOT_DONE, "statusCategory = Done") else if (where.isBlank()) "statusCategory = Done" else "($where) AND statusCategory = Done"
    return "$done ORDER BY updated DESC"
}

/** Jira Cloud REST v3, called straight from the device with basic auth. */
class JiraSource(
    private val http: HttpClient,
    private val config: JiraConfig,
    /** Compiles photos before they are uploaded as attachments; null keeps Jira read-only for photos. */
    private val compiler: ImageCompiler? = null,
) : TaskSource {
    override val kind = SourceKind.JIRA

    private val base = config.baseUrl.trimEnd('/')
    private val auth = "Basic " + Base64.Default.encode("${config.email}:${config.apiToken}".encodeToByteArray())
    private var accountId: String? = null

    private fun HttpRequestBuilder.authed() {
        header(HttpHeaders.Authorization, auth)
        header(HttpHeaders.Accept, "application/json")
    }

    override suspend fun list(): List<TaskItem> {
        requireConfig()
        val res = http.post("$base/rest/api/3/search/jql") {
            authed()
            contentType(ContentType.Application.Json)
            setBody(SearchRequest(jql = config.jql, fields = FIELDS, maxResults = 50))
        }.ensureOk("Buscar en Jira").body<SearchResponse>()
        return res.issues.map { it.toItem() }
    }

    /** The configured search turned to finished issues: same filter, statusCategory = Done, newest first. */
    override suspend fun listDone(): List<TaskItem> {
        requireConfig()
        val res = http.post("$base/rest/api/3/search/jql") {
            authed()
            contentType(ContentType.Application.Json)
            setBody(SearchRequest(jql = doneJql(config.jql), fields = FIELDS, maxResults = 50))
        }.ensureOk("Buscar finalizadas en Jira").body<SearchResponse>()
        return res.issues.map { it.toItem() }
    }

    override suspend fun create(task: NewTask): TaskItem {
        requireConfig()
        val title = task.title.trim()
        if (title.isEmpty()) throw TaskSourceException("El título no puede estar vacío")
        val issueTypeId = taskIssueTypeId()
        val me = myAccountId()
        val body = buildJsonObject {
            putJsonObject("fields") {
                putJsonObject("project") { put("key", config.project) }
                put("summary", title)
                putJsonObject("issuetype") { put("id", issueTypeId) }
                putJsonObject("assignee") { put("accountId", me) }
                if (task.description.isNotBlank()) put("description", adf(task.description))
                task.dueAt?.let { put("duedate", kotlin.time.Instant.fromEpochMilliseconds(it).toString().take(10)) }
            }
        }
        val created = http.post("$base/rest/api/3/issue") {
            authed()
            contentType(ContentType.Application.Json)
            setBody(body)
        }.ensureOk("Crear en Jira").body<CreatedIssue>()
        return get(created.key)
    }

    override suspend fun statuses(id: String): List<String> =
        transitions(id).map { it.to.name }.distinct()

    override suspend fun setStatus(id: String, status: String): TaskItem {
        val transition = transitions(id).firstOrNull { it.to.name == status || it.name == status }
            ?: throw TaskSourceException("No hay transición a \"$status\" para $id")
        http.post("$base/rest/api/3/issue/$id/transitions") {
            authed()
            contentType(ContentType.Application.Json)
            setBody(buildJsonObject { putJsonObject("transition") { put("id", transition.id) } })
        }.ensureOk("Cambiar estado en Jira")
        return get(id)
    }

    override suspend fun delete(id: String) {
        requireConfig()
        http.delete("$base/rest/api/3/issue/$id") { authed() }.ensureOk("Eliminar $id en Jira")
    }

    override val acceptsPhotos get() = compiler != null

    /** Compiles the photo to [ImageSpec] and uploads it as an attachment of the issue. */
    override suspend fun attach(taskId: String, upload: ImageUpload): TaskAttachment {
        requireConfig()
        val c = compiler ?: throw TaskSourceException("Jira no guarda fotos desde aquí")
        val img = c.compile(upload)
        val saved = http.submitFormWithBinaryData(
            url = "$base/rest/api/3/issue/$taskId/attachments",
            formData = formData {
                append("file", img.data, Headers.build {
                    append(HttpHeaders.ContentType, img.mime)
                    append(HttpHeaders.ContentDisposition, "filename=\"${img.filename.replace("\"", "")}\"")
                })
            },
        ) {
            authed()
            // Jira refuses attachment uploads without this anti-XSRF opt-out.
            header("X-Atlassian-Token", "no-check")
            timeout { requestTimeoutMillis = UPLOAD_TIMEOUT_MILLIS }
        }.ensureOk("Subir la foto a $taskId").body<List<Attachment>>().first()
        return TaskAttachment(saved.id, saved.filename, saved.mimeType, saved.size, saved.content, saved.thumbnail, img.width, img.height)
    }

    override suspend fun detach(taskId: String, attachmentId: String) {
        requireConfig()
        http.delete("$base/rest/api/3/attachment/$attachmentId") { authed() }.ensureOk("Borrar la foto de $taskId")
    }

    /**
     * Downloads an attachment (or its thumbnail) with this source's credentials. Only URLs on the
     * configured Jira site are fetched, so the token never goes anywhere else.
     */
    suspend fun download(url: String): ByteArray {
        requireConfig()
        if (!url.startsWith("$base/")) throw TaskSourceException("El adjunto no es de $base")
        return http.get(url) { authed() }.ensureOk("Descargar el adjunto").body()
    }

    /** An attachment by id, through this source's credentials, so agents can fetch it from the hub. */
    override suspend fun image(attachmentId: String, thumb: Boolean): ImageBytes {
        requireConfig()
        if (!attachmentId.all { it.isDigit() }) throw TaskSourceException("Id de adjunto inválido: $attachmentId")
        val res = http.get("$base/rest/api/3/attachment/${if (thumb) "thumbnail" else "content"}/$attachmentId") { authed() }
            .ensureOk("Descargar el adjunto $attachmentId")
        return ImageBytes(res.contentType()?.withoutParameters()?.toString() ?: "application/octet-stream", res.body())
    }

    private suspend fun get(key: String): TaskItem =
        http.get("$base/rest/api/3/issue/$key?fields=${FIELDS.joinToString(",")}") { authed() }
            .ensureOk("Leer $key").body<Issue>().toItem()

    private suspend fun transitions(id: String): List<Transition> {
        requireConfig()
        return http.get("$base/rest/api/3/issue/$id/transitions") { authed() }
            .ensureOk("Leer transiciones").body<TransitionsResponse>().transitions
    }

    private suspend fun myAccountId(): String = accountId ?: http.get("$base/rest/api/3/myself") { authed() }
        .ensureOk("Leer usuario").body<Myself>().accountId.also { accountId = it }

    /** Prefers a "Task"/"Tarea" type; otherwise the first non-subtask type of the project. */
    private suspend fun taskIssueTypeId(): String {
        val types = http.get("$base/rest/api/3/issue/createmeta/${config.project}/issuetypes") { authed() }
            .ensureOk("Leer tipos de issue").body<IssueTypesResponse>()
            .issueTypes.filterNot { it.subtask }
        val preferred = types.firstOrNull { it.name.equals("Task", true) || it.name.equals("Tarea", true) }
        return (preferred ?: types.firstOrNull())?.id
            ?: throw TaskSourceException("El proyecto ${config.project} no tiene tipos de issue")
    }

    private fun requireConfig() {
        if (!config.isComplete) throw TaskSourceException("Falta configurar Jira (URL, correo y token)")
    }

    private fun Issue.toItem() = TaskItem(
        id = key,
        title = fields.summary,
        status = fields.status?.name ?: "?",
        source = SourceKind.JIRA,
        url = "$base/browse/$key",
        updatedAt = fields.updated?.let(::parseJiraTime) ?: 0,
        dueAt = fields.duedate?.let(::parseJiraDate),
        description = fields.description?.toPlainText().orEmpty(),
        fields = details(fields),
        attachments = fields.attachment.map { TaskAttachment(it.id, it.filename, it.mimeType, it.size, it.content, it.thumbnail) },
        comments = fields.comment?.comments.orEmpty().takeLast(MAX_COMMENTS).map {
            TaskComment(it.author?.displayName ?: "?", parseJiraTime(it.created) ?: 0, it.body?.toPlainText().orEmpty())
        },
    )

    /** The issue's facts in the order a person scans them; empty ones are left out. */
    private fun details(f: Fields): List<TaskField> = listOfNotNull(
        f.issuetype?.name?.let { TaskField("Tipo", it) },
        f.priority?.name?.let { TaskField("Prioridad", it) },
        f.parent?.let { TaskField("Padre", listOf(it.key, it.fields?.summary.orEmpty()).filter(String::isNotBlank).joinToString(" · ")) },
        f.assignee?.displayName?.let { TaskField("Asignado", it) },
        f.reporter?.displayName?.let { TaskField("Reportó", it) },
        f.labels.takeIf { it.isNotEmpty() }?.let { TaskField("Etiquetas", it.joinToString(", ")) },
        f.components.takeIf { it.isNotEmpty() }?.let { c -> TaskField("Componentes", c.joinToString(", ") { it.name }) },
        f.duedate?.let { TaskField("Vence", it) },
        f.created?.let { TaskField("Creado", it.take(10)) },
        f.resolution?.name?.let { TaskField("Resolución", it) },
    )

    private fun adf(text: String): JsonObject = buildJsonObject {
        put("type", "doc")
        put("version", 1)
        putJsonArray("content") {
            text.split("\n").forEach { line ->
                addJsonObject {
                    put("type", "paragraph")
                    if (line.isNotBlank()) {
                        putJsonArray("content") {
                            addJsonObject {
                                put("type", "text")
                                put("text", line)
                            }
                        }
                    }
                }
            }
        }
    }

    @Serializable private data class SearchRequest(val jql: String, val fields: List<String>, val maxResults: Int)
    @Serializable private data class SearchResponse(val issues: List<Issue> = emptyList())
    @Serializable private data class Issue(val key: String, val fields: Fields)
    @Serializable private data class Fields(
        val summary: String = "",
        val status: Named? = null,
        val updated: String? = null,
        val created: String? = null,
        val description: AdfNode? = null,
        val issuetype: Named? = null,
        val priority: Named? = null,
        val resolution: Named? = null,
        val assignee: Person? = null,
        val reporter: Person? = null,
        val labels: List<String> = emptyList(),
        val components: List<Named> = emptyList(),
        val duedate: String? = null,
        val parent: Parent? = null,
        val comment: Comments? = null,
        val attachment: List<Attachment> = emptyList(),
    )
    @Serializable private data class Attachment(
        val id: String,
        val filename: String = "",
        val mimeType: String = "application/octet-stream",
        val size: Long = 0,
        val content: String,
        val thumbnail: String? = null,
    )
    @Serializable private data class Person(val displayName: String? = null)
    @Serializable private data class Parent(val key: String, val fields: ParentFields? = null)
    @Serializable private data class ParentFields(val summary: String = "")
    @Serializable private data class Comments(val comments: List<Comment> = emptyList())
    @Serializable private data class Comment(val author: Person? = null, val created: String = "", val body: AdfNode? = null)
    @Serializable private data class Named(val name: String)
    @Serializable private data class CreatedIssue(val key: String)
    @Serializable private data class Myself(val accountId: String)
    @Serializable private data class TransitionsResponse(val transitions: List<Transition> = emptyList())
    @Serializable private data class Transition(val id: String, val name: String, val to: Named)
    @Serializable private data class IssueTypesResponse(val issueTypes: List<IssueType> = emptyList())
    @Serializable private data class IssueType(val id: String, val name: String, val subtask: Boolean = false)
}

/** Jira sends "2026-12-10T21:30:00.000-0500"; ISO-8601 parsing wants the offset as "-05:00". */
/** What the app reads from each issue: enough to use Jira as the shared database it is. */
private val FIELDS = listOf(
    "summary", "status", "updated", "created", "description", "issuetype", "priority", "resolution",
    "assignee", "reporter", "labels", "components", "duedate", "parent", "comment", "attachment",
)
private const val MAX_COMMENTS = 20

/** Jira dates arrive as "2026-12-10"; noon UTC keeps the calendar day in American time zones. */
internal fun parseJiraDate(raw: String): Long? =
    runCatching { kotlin.time.Instant.parse("${raw.trim().take(10)}T12:00:00Z").toEpochMilliseconds() }.getOrNull()

internal fun parseJiraTime(raw: String): Long? {
    val iso = Regex("""([+-]\d{2})(\d{2})$""").replace(raw.trim()) { "${it.groupValues[1]}:${it.groupValues[2]}" }
    return runCatching { kotlin.time.Instant.parse(iso).toEpochMilliseconds() }.getOrNull()
}
