package dev.ossavemu.backlog.ui

import io.ktor.client.HttpClient
import kotlin.coroutines.cancellation.CancellationException
import dev.ossavemu.backlog.core.JiraConfig

import kotlin.time.Clock
import dev.ossavemu.backlog.core.TaskSourceException
import dev.ossavemu.backlog.core.syncMailLog
import dev.ossavemu.backlog.core.MailHubClient
import dev.ossavemu.backlog.core.GraphMailer
import dev.ossavemu.backlog.core.GraphAuth
import dev.ossavemu.backlog.core.MailboxTools
import dev.ossavemu.backlog.core.GraphDirectory
import dev.ossavemu.backlog.core.MacUnavailable
import dev.ossavemu.backlog.core.MacLocator
import dev.ossavemu.backlog.core.MacConfig
import dev.ossavemu.backlog.core.RemoteInfo
import dev.ossavemu.backlog.core.REMOTE_KEY_HEADER
import dev.ossavemu.backlog.core.parsePairingLink
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.plugin
import io.ktor.http.Url
import kotlin.concurrent.Volatile
import dev.ossavemu.backlog.core.STYLE_QUESTION
import io.ktor.client.request.get
import dev.ossavemu.backlog.core.MailAudit
import dev.ossavemu.backlog.core.AuditedRoutineApi
import dev.ossavemu.backlog.core.HaikuClient
import dev.ossavemu.backlog.core.MailChat
import dev.ossavemu.backlog.core.MailSecrets
import dev.ossavemu.backlog.core.MailLogStore

import dev.ossavemu.backlog.core.parseDbImageUrl
import dev.ossavemu.backlog.core.TaskItem
import dev.ossavemu.backlog.core.TaskAttachment
import dev.ossavemu.backlog.core.ImageUpload
import dev.ossavemu.backlog.core.HubImageCompiler
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import androidx.compose.ui.graphics.ImageBitmap
import app.cash.sqldelight.db.SqlDriver
import dev.ossavemu.backlog.core.AuditLog
import dev.ossavemu.backlog.core.AuditedTaskSource
import dev.ossavemu.backlog.core.Alarm
import dev.ossavemu.backlog.core.AlarmBoard
import dev.ossavemu.backlog.core.AlarmClient
import dev.ossavemu.backlog.core.NewAlarm
import dev.ossavemu.backlog.core.HubClient
import dev.ossavemu.backlog.core.JiraSource
import dev.ossavemu.backlog.core.MacSource
import dev.ossavemu.backlog.core.NewTask
import dev.ossavemu.backlog.core.PhoneSync
import dev.ossavemu.backlog.core.Report
import dev.ossavemu.backlog.core.ReportFeed
import dev.ossavemu.backlog.core.RoutineBoard
import dev.ossavemu.backlog.core.RoutineClient
import dev.ossavemu.backlog.core.SourceKind
import dev.ossavemu.backlog.core.SqlTaskSource
import dev.ossavemu.backlog.core.TaskSource
import dev.ossavemu.backlog.core.TaskRef
import dev.ossavemu.backlog.core.TaskStore
import dev.ossavemu.backlog.core.newHttpClient
import dev.ossavemu.backlog.db.TaskDb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Decoded-image LRU cache plus photo attach/detach on the task sources. */
class AttachmentCache(
    private val http: HttpClient,
    private val sources: () -> Map<SourceKind, TaskSource>,
    private val jira: () -> JiraConfig,
    private val onChanged: (SourceKind) -> Unit,
) {
    private val images = LinkedHashMap<String, ImageBitmap>()
    private val imagesLock = Mutex()
    /**
     * An attachment (or its thumbnail) as an image: from a task database ("db:" addresses) or from
     * Jira with the credentials in Settings. Kept in a small least-recently-used cache; null when
     * it cannot be shown.
     */
    suspend fun image(url: String, maxSide: Int): ImageBitmap? {
        val key = "$maxSide|$url"
        imagesLock.withLock {
            // Least recently used: a hit moves to the end; eviction takes from the front.
            images.remove(key)?.let { hit -> images[key] = hit; return hit }
        }
        val bitmap = try {
            val bytes = withContext(Dispatchers.IO) {
                parseDbImageUrl(url)?.let { (kind, id, thumb) -> sources().getValue(kind).image(id, thumb).bytes }
                    ?: JiraSource(http, jira()).download(url)
            }
            withContext(Dispatchers.Default) { decodeImage(bytes, maxSide) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return null
        imagesLock.withLock {
            images[key] = bitmap
            while (images.size > IMAGE_CACHE_SIZE) images.remove(images.keys.first())
        }
        return bitmap
    }

    fun acceptsPhotos(kind: SourceKind): Boolean = sources()[kind]?.acceptsPhotos == true

    /** Compiles and stores a photo on the task, then reloads its source so the gallery shows it. */
    suspend fun attachPhoto(item: TaskItem, upload: ImageUpload): TaskAttachment {
        val saved = sources().getValue(item.source).attach(item.id, upload)
        onChanged(item.source)
        return saved
    }

    suspend fun detachPhoto(item: TaskItem, attachment: TaskAttachment) {
        sources().getValue(item.source).detach(item.id, attachment.id)
        imagesLock.withLock { images.keys.removeAll { it.endsWith(attachment.url) || it.endsWith(attachment.thumbnailUrl.orEmpty()) } }
        onChanged(item.source)
    }
}

private const val IMAGE_CACHE_SIZE = 40
