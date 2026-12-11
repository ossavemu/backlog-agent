package dev.ossavemu.backlog.ui

import io.ktor.client.HttpClient
import kotlin.coroutines.cancellation.CancellationException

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

/** Correo: keys behind the fingerprint, Graph/Haiku clients, chat and hub log sync. */
class MailCoordinator(
    private val scope: CoroutineScope,
    private val http: HttpClient,
    private val kv: KeyValueStore,
    db: TaskDb,
    private val audit: AuditLog,
    private val macConfig: () -> MacConfig,
) {
    // ---- Correo: works with the Mac off; keys behind the fingerprint; log synced to the hub later.
    val mailLog = MailLogStore(db, Dispatchers.IO)
    val mailVault = MailVault(kv, platformCipher())

    /** The keys in memory while Correo is unlocked; null when locked. Never logged. */
    private var mailKeys: MailSecrets? = null
    val mailUnlocked = MutableStateFlow(false)
    private fun keys(): MailSecrets = mailKeys ?: throw TaskSourceException("Correo bloqueado: pon tu huella")

    private val graph = GraphAuth(http, ::keys)
    private val haiku = HaikuClient(http, ::keys)
    /** Whether the last mailbox question reached the Mac; null until one is asked. */
    val macMailbox = MutableStateFlow<Boolean?>(null)
    private suspend fun askMac(question: String): String = try {
        MailHubClient(http, macConfig()).ask(question).also { macMailbox.value = true }
    } catch (e: MacUnavailable) {
        macMailbox.value = false
        throw e
    }
    private val mailbox = MailboxTools(GraphDirectory(http, graph, ::keys), ::askMac)

    /** The user's writing style as Haiku described it from their sent mail; empty until learned. */
    val mailStyle = MutableStateFlow(kv.get(STYLE_KEY).orEmpty())
    val learningStyle = MutableStateFlow(false)

    val mailChat = MailChat(
        brain = haiku,
        sender = GraphMailer(http, graph, ::keys),
        log = mailLog,
        tools = mailbox,
        style = { mailStyle.value },
        audit = MailAudit { action, target, detail, error -> audit.record("MAIL", action, target, detail, error) },
        from = { keys().from },
        today = { Clock.System.now().toString().take(10) },
        onSent = { syncMail() },
    )

    /** After a fingerprint: opens the stored keys. */
    suspend fun unlockMail() {
        try {
            mailKeys = withContext(Dispatchers.Default) { mailVault.read() }
            mailUnlocked.value = true
            audit.record("MAIL", "unlock")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            audit.record("MAIL", "unlock", error = e)
            throw e
        }
    }

    /** After a fingerprint: brings the keys from the Mac's Key Vault once and seals them. */
    suspend fun fetchMailKeys() {
        try {
            val keys = MailHubClient(http, macConfig()).credentials()
            withContext(Dispatchers.Default) { mailVault.store(keys) }
            mailKeys = keys
            mailUnlocked.value = true
            audit.record("MAIL", "keys_fetched")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            audit.record("MAIL", "keys_fetched", error = e)
            throw e
        }
    }

    /**
     * Reads the last sent emails and has Haiku write the style guide the agent follows. Only the style
     * is kept (no recipients, no content). Throws when the mailbox cannot be read yet.
     */
    suspend fun learnMailStyle() {
        learningStyle.value = true
        try {
            val guide = try {
                askMac(STYLE_QUESTION).trim()
            } catch (e: MacUnavailable) {
                throw TaskSourceException("Para aprender tu estilo el Mac debe estar encendido: ${e.message}", e)
            }
            if (guide.isBlank()) throw TaskSourceException("No llegó la guía de estilo")
            kv.putAll(mapOf(STYLE_KEY to guide))
            mailStyle.value = guide
            audit.record("MAIL", "style_learned", detail = "chars=${guide.length}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            audit.record("MAIL", "style_learned", error = e)
            throw e
        } finally {
            learningStyle.value = false
        }
    }

    fun lockMail() {
        if (mailKeys != null) scope.launch { audit.record("MAIL", "lock") }
        mailKeys = null
        graph.clear()
        mailUnlocked.value = false
    }

    /** Removes the keys from the phone; Correo needs the Mac again to work. */
    fun forgetMailKeys() {
        lockMail()
        mailVault.forget()
        scope.launch { mailChat.reset() }
        kv.putAll(mapOf(STYLE_KEY to ""))
        mailStyle.value = ""
        scope.launch { audit.record("MAIL", "keys_forgotten") }
    }

    /** Pushes sent mail to the hub; when the Mac is off it waits for the next sync. */
    suspend fun syncMail() {
        if (!macConfig().isComplete) return
        try {
            val n = syncMailLog(mailLog, MailHubClient(http, macConfig()))
            if (n > 0) audit.record("MAIL", "log_sync", detail = "records=$n")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            audit.record("MAIL", "log_sync", error = e)
        }
    }
}

internal const val STYLE_KEY = "mail_style_v1"
