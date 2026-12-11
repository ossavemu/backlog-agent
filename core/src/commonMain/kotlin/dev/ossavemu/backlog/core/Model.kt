package dev.ossavemu.backlog.core

import kotlinx.serialization.Serializable

/** Where a task lives. Each source is an independent task repository. */
@Serializable
enum class SourceKind(val label: String) {
    JIRA("Jira"),
    MAC("Mac"),
    PHONE("Celular"),
}

@Serializable
data class TaskItem(
    val id: String,
    val title: String,
    val description: String = "",
    val status: String,
    val source: SourceKind,
    val url: String? = null,
    val updatedAt: Long = 0,
    /** When it is due (epoch millis), whatever the source calls it; null = no due date. */
    val dueAt: Long? = null,
    /** Everything else the source knows, in display order: type, priority, people, dates... */
    val fields: List<TaskField> = emptyList(),
    /** Discussion on the task, oldest first. */
    val comments: List<TaskComment> = emptyList(),
    /** Files attached to the task; images are shown in a gallery. */
    val attachments: List<TaskAttachment> = emptyList(),
)

/** A file on a task. [url] and [thumbnailUrl] need the source's credentials to download. */
@Serializable
data class TaskAttachment(
    val id: String,
    val filename: String,
    val mimeType: String,
    val size: Long,
    val url: String,
    val thumbnailUrl: String? = null,
    val width: Int = 0,
    val height: Int = 0,
) {
    val isImage: Boolean get() = mimeType.startsWith("image/")
}

/** One labelled fact about a task, e.g. "Prioridad" / "Alta". */
@Serializable
data class TaskField(val label: String, val value: String)

@Serializable
data class TaskComment(val author: String, val at: Long, val body: String)

@Serializable
data class NewTask(val title: String, val description: String = "", val dueAt: Long? = null)

@Serializable
data class StatusChange(val status: String)

/** Common contract for Jira, the Mac database and the phone database. */
interface TaskSource {
    val kind: SourceKind
    suspend fun list(): List<TaskItem>

    /** Finished tasks, newest first. Sources that keep everything filter [list]; Jira searches for them. */
    suspend fun listDone(): List<TaskItem> = list().filter { stageOf(it.status) == Stage.DONE }.sortedByDescending { it.updatedAt }
    suspend fun create(task: NewTask): TaskItem
    /** Statuses the task can move to from where it is now. */
    suspend fun statuses(id: String): List<String>
    suspend fun setStatus(id: String, status: String): TaskItem
    /** Permanently deletes the task from its repository. */
    suspend fun delete(id: String)

    /** Whether [attach] works here (the task databases), so the app offers "Añadir foto". */
    val acceptsPhotos: Boolean get() = false

    /** Compiles a photo to [ImageSpec] and stores it on the task. */
    suspend fun attach(taskId: String, upload: ImageUpload): TaskAttachment =
        throw TaskSourceException("${kind.label} no guarda fotos")

    suspend fun detach(taskId: String, attachmentId: String): Unit =
        throw TaskSourceException("${kind.label} no guarda fotos")

    /** A stored image, or its thumbnail. */
    suspend fun image(attachmentId: String, thumb: Boolean): ImageBytes =
        throw TaskSourceException("${kind.label} no guarda fotos")
}

class TaskSourceException(message: String, cause: Throwable? = null) : Exception(message, cause)
