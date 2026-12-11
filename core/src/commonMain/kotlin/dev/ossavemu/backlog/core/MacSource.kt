package dev.ossavemu.backlog.core

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.encodeURLPathPart

data class MacConfig(val baseUrl: String, val token: String) {
    val isComplete get() = baseUrl.isNotBlank() && token.isNotBlank()
}

/** Tasks stored in SQLite on the Mac, served by the macServer module. */
class MacSource(
    private val http: HttpClient,
    private val config: MacConfig,
) : TaskSource {
    override val kind = SourceKind.MAC
    private val base = config.baseUrl.trimEnd('/')

    private fun HttpRequestBuilder.authed() {
        if (!config.isComplete) throw TaskSourceException("Falta el token del celular en Ajustes, o el Mac no está en tu Wi-Fi")
        bearerAuth(config.token)
    }

    override suspend fun list(): List<TaskItem> =
        http.get("$base/v1/sources/mac/tasks") { authed() }.ensureOk("Leer tareas del Mac").body()

    override suspend fun create(task: NewTask): TaskItem =
        http.post("$base/v1/sources/mac/tasks") {
            authed()
            contentType(ContentType.Application.Json)
            setBody(task)
        }.ensureOk("Crear en el Mac").body()

    override suspend fun statuses(id: String): List<String> =
        http.get("$base/v1/sources/mac/tasks/${id.encodeURLPathPart()}/statuses") { authed() }.ensureOk("Leer estados").body()

    override suspend fun delete(id: String) {
        http.delete("$base/v1/sources/mac/tasks/${id.encodeURLPathPart()}") { authed() }.ensureOk("Eliminar en el Mac")
    }

    override suspend fun setStatus(id: String, status: String): TaskItem =
        http.post("$base/v1/sources/mac/tasks/${id.encodeURLPathPart()}/status") {
            authed()
            contentType(ContentType.Application.Json)
            setBody(StatusChange(status))
        }.ensureOk("Cambiar estado en el Mac").body()

    override val acceptsPhotos get() = true

    override suspend fun attach(taskId: String, upload: ImageUpload): TaskAttachment =
        http.post("$base/v1/sources/mac/tasks/${taskId.encodeURLPathPart()}/attachments") {
            authed()
            imageBody(upload)
        }.ensureOk("Guardar la foto en el Mac").body()

    override suspend fun detach(taskId: String, attachmentId: String) {
        http.delete("$base/v1/sources/mac/tasks/${taskId.encodeURLPathPart()}/attachments/${attachmentId.encodeURLPathPart()}") { authed() }
            .ensureOk("Borrar la foto en el Mac")
    }

    override suspend fun image(attachmentId: String, thumb: Boolean): ImageBytes {
        val res = http.get("$base/v1/sources/mac/attachments/${attachmentId.encodeURLPathPart()}") {
            authed()
            if (thumb) parameter("thumb", "true")
        }.ensureOk("Leer la foto del Mac")
        return ImageBytes(res.contentType()?.withoutParameters()?.toString() ?: ImageSpec.JPEG, res.body())
    }
}
