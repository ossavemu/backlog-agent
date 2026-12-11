package dev.ossavemu.backlog.core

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

/** Jira Cloud REST v3, called straight from the device with basic auth. */
class JiraSource(
    private val http: HttpClient,
    private val config: JiraConfig,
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
            setBody(SearchRequest(jql = config.jql, fields = listOf("summary", "status", "updated"), maxResults = 50))
        }.ensureOk("Buscar en Jira").body<SearchResponse>()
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

    private suspend fun get(key: String): TaskItem =
        http.get("$base/rest/api/3/issue/$key?fields=summary,status,updated") { authed() }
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
    @Serializable private data class Fields(val summary: String = "", val status: Named? = null)
    @Serializable private data class Named(val name: String)
    @Serializable private data class CreatedIssue(val key: String)
    @Serializable private data class Myself(val accountId: String)
    @Serializable private data class TransitionsResponse(val transitions: List<Transition> = emptyList())
    @Serializable private data class Transition(val id: String, val name: String, val to: Named)
    @Serializable private data class IssueTypesResponse(val issueTypes: List<IssueType> = emptyList())
    @Serializable private data class IssueType(val id: String, val name: String, val subtask: Boolean = false)
}
