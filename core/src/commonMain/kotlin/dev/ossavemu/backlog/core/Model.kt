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
)

@Serializable
data class NewTask(val title: String, val description: String = "")

@Serializable
data class StatusChange(val status: String)

/** Common contract for Jira, the Mac database and the phone database. */
interface TaskSource {
    val kind: SourceKind
    suspend fun list(): List<TaskItem>
    suspend fun create(task: NewTask): TaskItem
    /** Statuses the task can move to from where it is now. */
    suspend fun statuses(id: String): List<String>
    suspend fun setStatus(id: String, status: String): TaskItem
    /** Permanently deletes the task from its repository. */
    suspend fun delete(id: String)
}

class TaskSourceException(message: String, cause: Throwable? = null) : Exception(message, cause)
