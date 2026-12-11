package dev.ossavemu.backlog.core

import kotlinx.serialization.Serializable

/**
 * How a photo is stored. The hub "compiles" every upload to this spec before it reaches SQLite:
 * EXIF orientation applied and metadata (GPS included) dropped, longest side at most [MAX_SIDE]
 * with high-quality resampling, JPEG at [JPEG_QUALITY] for photos and lossless PNG when the image
 * has transparency, plus a [THUMB_SIDE] thumbnail.
 */
object ImageSpec {
    const val MAX_SIDE = 2560
    const val JPEG_QUALITY = 0.92f
    const val THUMB_SIDE = 480
    const val THUMB_QUALITY = 0.82f
    const val MAX_UPLOAD_BYTES = 25L * 1024 * 1024
    const val JPEG = "image/jpeg"
    const val PNG = "image/png"
}

/** A photo as picked, before compiling: any format the hub can read (JPEG, PNG, WebP, GIF, BMP). */
class ImageUpload(val filename: String, val mime: String, val bytes: ByteArray)

/** A photo compiled to [ImageSpec], ready to store. */
class CompiledImage(
    val filename: String,
    val mime: String,
    val width: Int,
    val height: Int,
    val data: ByteArray,
    val thumb: ByteArray,
    val thumbMime: String,
)

/** Turns an upload into a [CompiledImage]; the hub does it in process, the phone asks the hub. */
fun interface ImageCompiler {
    suspend fun compile(upload: ImageUpload): CompiledImage
}

/** Wire form of [CompiledImage] (POST /v1/images/compile answers with it). */
@Serializable
data class CompiledImageDto(
    val filename: String,
    val mime: String,
    val width: Int,
    val height: Int,
    val data: String,
    val thumb: String,
    val thumbMime: String,
)

/** Bytes of a stored image plus their type. */
class ImageBytes(val mime: String, val bytes: ByteArray)

/** "photo.heic" compiled to JPEG becomes "photo.jpg": the name follows the stored format. */
fun compiledName(original: String, mime: String): String {
    val base = original.substringAfterLast('/').substringBeforeLast('.').ifBlank { "foto" }
    return base + if (mime == ImageSpec.PNG) ".png" else ".jpg"
}

/** Address of an image kept in a task database: "db:mac/<id>" or "db:phone/<id>?thumb". */
fun dbImageUrl(kind: SourceKind, id: String, thumb: Boolean = false): String =
    "db:${kind.name.lowercase()}/$id" + if (thumb) "?thumb" else ""

/** The parts of a [dbImageUrl]; null for any other address. */
fun parseDbImageUrl(url: String): Triple<SourceKind, String, Boolean>? {
    if (!url.startsWith("db:")) return null
    val rest = url.removePrefix("db:")
    val kind = SourceKind.entries.firstOrNull { rest.startsWith(it.name.lowercase() + "/") } ?: return null
    val tail = rest.removePrefix(kind.name.lowercase() + "/")
    val thumb = tail.endsWith("?thumb")
    val id = tail.removeSuffix("?thumb")
    return if (id.isBlank()) null else Triple(kind, id, thumb)
}
