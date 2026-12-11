package dev.ossavemu.backlog.core

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.encodeURLParameter
import kotlin.io.encoding.Base64

/** Header carrying the picked file's name (URL-encoded) on raw image uploads. */
const val FILENAME_HEADER = "X-Filename"

/** Compiling a large photo takes a moment on the Mac; uploads get this long. */
const val UPLOAD_TIMEOUT_MILLIS = 120_000L

/** Puts an [ImageUpload] in a request: raw bytes, its type, and its name in [FILENAME_HEADER]. */
internal fun HttpRequestBuilder.imageBody(upload: ImageUpload) {
    header(FILENAME_HEADER, upload.filename.encodeURLParameter())
    contentType(runCatching { ContentType.parse(upload.mime) }.getOrDefault(ContentType.Application.OctetStream))
    setBody(upload.bytes)
    timeout { requestTimeoutMillis = UPLOAD_TIMEOUT_MILLIS }
}

/** The phone's compiler: the hub on the Mac does the work (POST /v1/images/compile). */
class HubImageCompiler(private val http: HttpClient, private val config: () -> MacConfig) : ImageCompiler {
    override suspend fun compile(upload: ImageUpload): CompiledImage {
        val mac = config()
        if (!mac.isComplete) throw TaskSourceException("Para guardar fotos hace falta el Mac (el token del celular en Ajustes)")
        val dto = http.post(mac.baseUrl.trimEnd('/') + "/v1/images/compile") {
            bearerAuth(mac.token)
            imageBody(upload)
        }.ensureOk("Procesar la foto en el Mac").body<CompiledImageDto>()
        return CompiledImage(dto.filename, dto.mime, dto.width, dto.height, Base64.decode(dto.data), Base64.decode(dto.thumb), dto.thumbMime)
    }
}

fun CompiledImage.toDto() = CompiledImageDto(filename, mime, width, height, Base64.encode(data), Base64.encode(thumb), thumbMime)
