package dev.ossavemu.backlog.core

import kotlin.io.encoding.Base64

/**
 * A document the user picked in the mail chat. Haiku may read it ([analyze]), the email may carry
 * it ([attach]), or both: the user chooses per file before sending the message.
 */
class MailFile(
    val id: String,
    val name: String,
    val mime: String,
    val bytes: ByteArray,
    val analyze: Boolean,
    val attach: Boolean,
) {
    val size: Int get() = bytes.size

    /** How Haiku can read this file; null when it can only be attached. */
    val kind: ReadableKind? get() = readableKind(mime, name)

    fun with(analyze: Boolean = this.analyze, attach: Boolean = this.attach) = MailFile(id, name, mime, bytes, analyze, attach)

    /** Never the content: files end up in logs through string templates. */
    override fun toString() = "MailFile($name, $mime, $size B)"

    companion object {
        /** A freshly picked file: read by Haiku when it can, attached otherwise; the user changes either. */
        fun picked(name: String, mime: String, bytes: ByteArray): MailFile {
            val readable = readableKind(mime, name) != null
            return MailFile(newTaskId(), name, mime, bytes, analyze = readable, attach = !readable)
        }
    }
}

enum class ReadableKind { PDF, IMAGE, TEXT }

private val IMAGE_MIMES = setOf("image/jpeg", "image/png", "image/gif", "image/webp")
private val TEXT_MIMES = setOf("application/json", "application/xml", "application/csv")
private val TEXT_EXTENSIONS = setOf("txt", "md", "csv", "json", "xml", "log", "tsv", "yaml", "yml")

fun readableKind(mime: String, name: String): ReadableKind? {
    val ext = name.substringAfterLast('.', "").lowercase()
    return when {
        mime == "application/pdf" || ext == "pdf" -> ReadableKind.PDF
        mime in IMAGE_MIMES -> ReadableKind.IMAGE
        mime.startsWith("text/") || mime in TEXT_MIMES || ext in TEXT_EXTENSIONS -> ReadableKind.TEXT
        else -> null
    }
}

/** All attachments of one email together: Graph's sendMail stops at 4 MB and base64 adds a third. */
const val ATTACH_MAX_BYTES = 3 * 1024 * 1024

/** One file Haiku reads; larger ones would crowd the conversation that is sent on every turn. */
const val ANALYZE_MAX_BYTES = 10 * 1024 * 1024

/** The most the phone loads from the picker at all. */
const val PICK_MAX_BYTES = 15 * 1024 * 1024

/** A text file is cut here before Haiku reads it. */
const val ANALYZE_TEXT_MAX_CHARS = 200_000

/** Why [f] cannot go as chosen, or null. */
fun fileProblem(f: MailFile): String? = when {
    !f.analyze && !f.attach -> "Elige analizar, adjuntar o ambas para «${f.name}»"
    f.analyze && f.kind == null -> "Haiku solo lee PDF, imágenes y texto: «${f.name}» solo se puede adjuntar"
    f.analyze && f.size > ANALYZE_MAX_BYTES -> "«${f.name}» pesa más de ${sizeLabel(ANALYZE_MAX_BYTES)} para analizarlo"
    f.attach && f.size > ATTACH_MAX_BYTES -> "«${f.name}» pesa más de ${sizeLabel(ATTACH_MAX_BYTES)} para adjuntarlo"
    else -> null
}

/** Why these attachments cannot go in one email, or null. */
fun attachmentsProblem(files: List<MailFile>): String? =
    if (files.sumOf { it.size.toLong() } > ATTACH_MAX_BYTES) "Los adjuntos suman más de ${sizeLabel(ATTACH_MAX_BYTES)}" else null

/** The blocks that let Haiku read [this]: a document (PDF, text) or an image with its name before it. */
fun MailFile.readingBlocks(): List<ApiBlock> = when (kind) {
    ReadableKind.PDF -> listOf(ApiBlock("document", source = ApiSource("base64", "application/pdf", Base64.encode(bytes)), title = name))
    ReadableKind.TEXT -> listOf(ApiBlock("document", source = ApiSource("text", "text/plain", bytes.decodeToString().take(ANALYZE_TEXT_MAX_CHARS)), title = name))
    ReadableKind.IMAGE -> listOf(ApiBlock.text("Imagen: $name"), ApiBlock("image", source = ApiSource("base64", mime, Base64.encode(bytes))))
    null -> emptyList()
}

fun sizeLabel(bytes: Int): String = when {
    bytes >= 1024 * 1024 -> {
        val tenths = (bytes * 10L + 512 * 1024) / (1024 * 1024)
        if (tenths % 10 == 0L) "${tenths / 10} MB" else "${tenths / 10},${tenths % 10} MB"
    }
    bytes >= 1024 -> "${(bytes + 512) / 1024} KB"
    else -> "$bytes B"
}

fun MailFile.label(): String = "$name (${sizeLabel(size)})"

/** What the chat shows under the user's message for each file, without the bytes. */
data class FileNote(val name: String, val size: Int, val analyze: Boolean, val attach: Boolean)

fun MailFile.note() = FileNote(name, size, analyze, attach)
