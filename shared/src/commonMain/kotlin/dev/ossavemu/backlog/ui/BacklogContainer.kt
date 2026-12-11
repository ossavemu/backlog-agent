package dev.ossavemu.backlog.ui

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
import kotlin.coroutines.cancellation.CancellationException

/** The OS side of alarms: Android schedules them with AlarmManager and rings them. */
interface AlarmHost {
    /** Makes the OS schedule exactly these alarms (cancelling any other this app scheduled). */
    fun schedule(alarms: List<Alarm>)

    /** Rings now, as a real alarm would, so the user can hear it. */
    fun ringTest()
}

private const val STYLE_KEY = "mail_style_v1"
private const val NOTIFIED_KEY = "reports_notified_id"
private const val SEEN_KEY = "reports_seen_id"
private const val LISTEN_WAIT_SECONDS = 25

/** Decoded images kept in memory: a few galleries plus the one open full screen. */
private const val IMAGE_CACHE_SIZE = 40
private const val LISTEN_RETRY_MILLIS = 3_000L

private val PHONE_SEED = listOf(
    NewTask("Probar la app en el celular", "Tarea de ejemplo guardada en este dispositivo."),
    NewTask("Configurar Jira y el Mac en Ajustes"),
)

/**
 * Wires the three task repositories. The phone database is the device itself; every action
 * on any source (Jira and Mac included) is recorded in the phone's audit table.
 */
class BacklogContainer(driver: SqlDriver, private val kv: KeyValueStore, defaults: AppSettings) {
    private val db = TaskDb(driver)
    private val http = newHttpClient()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val settings = SettingsStore(kv, defaults)

    /** True while the hub is reached through its tunnel (the phone is away from home). */
    @Volatile private var away = false

    /** The hub as reached now: on the Wi-Fi by default, through the paired tunnel when away. */
    fun macConfig(): MacConfig {
        val s = settings.load()
        return if (away && s.remoteOn && s.remoteUrl.isNotBlank()) MacConfig(s.remoteUrl, s.macToken) else s.mac
    }

    init {
        // Requests to the paired tunnel carry the remote key; nothing else ever does.
        http.plugin(HttpSend).intercept { request ->
            val s = settings.load()
            if (s.remoteOn && s.remoteKey.isNotBlank() && request.url.host == remoteHost(s) && !request.headers.contains(REMOTE_KEY_HEADER)) {
                request.headers.append(REMOTE_KEY_HEADER, s.remoteKey)
            }
            execute(request)
        }
    }

    private fun remoteHost(s: AppSettings): String? = runCatching { Url(s.remoteUrl).host }.getOrNull()
    val audit = AuditLog(db, actor = "phone", io = Dispatchers.IO)

    /** Photos are compiled by the hub on the Mac, then stored here (phone) or uploaded (Jira). */
    private val compiler = HubImageCompiler(http) { macConfig() }
    private val phoneRaw = SqlTaskSource(db, SourceKind.PHONE, Dispatchers.IO, PHONE_SEED, compiler)
    private val phone: TaskSource = AuditedTaskSource(phoneRaw, audit)
    private var current: Map<SourceKind, TaskSource> = build()

    val store = TaskStore(
        scope = scope,
        sources = { current },
        // Before showing the phone's tasks, apply what Claude queued in the hub and upload a snapshot.
        // Before the Mac's tasks, check the route (Wi-Fi or tunnel); before the phone's, apply what
        // Claude queued in the hub and upload a snapshot.
        beforeRefresh = { kind ->
            when (kind) {
                SourceKind.MAC -> ensureMac()
                SourceKind.PHONE -> {
                    ensureMac()
                    syncPhone()
                }
                SourceKind.JIRA -> Unit
            }
        },
    )

    fun hub() = HubClient(http, macConfig())

    /** Claude's progress reports, read from the hub. */
    val reports = ReportFeed(
        fetch = { after, limit -> hub().reports(after, limit) },
        notifiedId = { kv.get(NOTIFIED_KEY)?.toLongOrNull() },
        setNotifiedId = { kv.putAll(mapOf(NOTIFIED_KEY to it.toString())) },
    )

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

    /** Checks whether the Mac answers (finding it again if its address changed), so Correo can say up front if the mailbox is out of reach. */
    suspend fun checkMac() {
        macMailbox.value = ensureMac()
    }

    private val locator = MacLocator(http)
    private val locating = Mutex()
    private var lastSearch = 0L

    /**
     * True when the hub answers. When it does not, or no address was ever saved, looks for it on the
     * saved address's network and on this phone's Wi-Fi, and saves the URL it finds: nobody types it.
     * A failed search is not repeated for a minute.
     */
    suspend fun ensureMac(): Boolean = locating.withLock {
        val s = settings.load()
        if (s.macToken.isBlank()) return@withLock false
        // Home first: the Wi-Fi address, as always.
        if (s.mac.isComplete && locator.answers(s.mac)) {
            route(away = false)
            return@withLock true
        }
        // Away: the paired tunnel, when it is switched on.
        if (s.remoteOn && s.remoteUrl.isNotBlank() && locator.answers(MacConfig(s.remoteUrl, s.macToken), MacLocator.REMOTE_PROBE_MILLIS)) {
            route(away = true)
            return@withLock true
        }
        val now = Clock.System.now().toEpochMilliseconds()
        if (now - lastSearch < MAC_SEARCH_PAUSE_MILLIS) return@withLock false
        lastSearch = now
        val found = locator.relocate(s.mac, nearby = localIpv4Addresses())
        if (found == null) {
            audit.record("APP", "mac_search", detail = "not found")
            return@withLock false
        }
        settings.save(s.copy(macUrl = found))
        away = false
        current = build()
        lastSearch = 0L
        audit.record("APP", "mac_relocated", detail = "the Mac answered at a new address")
        store.refreshAll()
        true
    }

    /** A pairing offer from the computer, waiting for the user's yes or no. */
    val remoteOffer = MutableStateFlow<RemoteInfo?>(null)

    /** Set by the platform to show the pairing offer as a system notification. */
    var pairNotifier: (() -> Unit)? = null

    /**
     * On the home Wi-Fi only: keeps the paired tunnel's address current (it changes whenever the
     * tunnel restarts) and surfaces a pairing offer made from the computer.
     */
    private suspend fun checkRemote() {
        if (away) return
        val s = settings.load()
        if (!s.mac.isComplete) return
        val info = try {
            HubClient(http, s.mac).remote()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return
        if (s.remoteOn && s.remoteKey == info.key && s.remoteUrl != info.url) {
            settings.save(s.copy(remoteUrl = info.url))
            audit.record("APP", "remote_url_updated")
        }
        val offered = info.offeredAt ?: return
        val handled = kv.get(OFFER_HANDLED_KEY)?.toLongOrNull() ?: 0L
        if (offered > handled && remoteOffer.value?.offeredAt != offered) {
            remoteOffer.value = info
            audit.record("APP", "remote_offer_received")
            if (!foreground) pairNotifier?.invoke()
        }
    }

    /**
     * The user said yes: saves the tunnel the hub handed over on the home Wi-Fi and switches
     * "Fuera de casa" on. Nothing to copy.
     */
    suspend fun acceptRemoteOffer() {
        val info = remoteOffer.value ?: return
        val s = settings.load()
        settings.save(s.copy(remoteOn = true, remoteUrl = info.url, remoteKey = info.key))
        audit.record("APP", "remote_pair", detail = "paired from the computer's offer")
        finishRemoteOffer(info)
    }

    suspend fun declineRemoteOffer() {
        val info = remoteOffer.value ?: return
        audit.record("APP", "remote_offer_declined")
        finishRemoteOffer(info)
    }

    private suspend fun finishRemoteOffer(info: RemoteInfo) {
        kv.putAll(mapOf(OFFER_HANDLED_KEY to (info.offeredAt ?: 0L).toString()))
        remoteOffer.value = null
        try {
            HubClient(http, settings.load().mac).clearRemoteOffer()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            audit.record("APP", "remote_offer_clear", error = e)
        }
    }

    /** Switches between the Wi-Fi and the tunnel; rebuilds the sources only when the route changes. */
    private suspend fun route(away: Boolean) {
        if (this.away == away) return
        this.away = away
        current = build()
        audit.record("APP", "mac_route", detail = if (away) "tunnel" else "local")
        store.refreshAll()
    }

    /**
     * Pairs the tunnel from the link the hub wrote: checks that the Mac answers through it with this
     * phone's token and the link's key, then saves it and switches the tunnel on. Returns why not, or null.
     */
    suspend fun pairRemote(link: String): String? {
        val pairing = parsePairingLink(link) ?: return "Ese link no sirve: debe ser https://…trycloudflare.com#k=…"
        val s = settings.load()
        if (s.macToken.isBlank()) return "Primero pon el token del celular"
        if (!locator.answers(MacConfig(pairing.url, s.macToken), MacLocator.REMOTE_PROBE_MILLIS, pairing.key)) {
            audit.record("APP", "remote_pair", error = TaskSourceException("no answer"))
            return "El Mac no respondió por ese link. ¿Está el túnel encendido?"
        }
        settings.save(s.copy(remoteOn = true, remoteUrl = pairing.url, remoteKey = pairing.key))
        audit.record("APP", "remote_pair", detail = "paired")
        ensureMac()
        return null
    }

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

    /** Records a UI action that has no other trace (a copied prompt, a test ring). */
    fun recordAction(action: String, target: String? = null, detail: String? = null) {
        scope.launch { audit.record("APP", action, target, detail) }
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

    /** Crons of the remote Claude session, edited here and applied by the session's poller. */
    val routines = RoutineBoard(scope, { AuditedRoutineApi(RoutineClient(http, macConfig()), audit) })

    /** Deletes Claude's reports in the hub; recorded in the phone's audit log. Throws on failure. */
    suspend fun clearReports() {
        try {
            reports.clear { hub().clearReports() }
            audit.record("HUB", "reports_clear")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            audit.record("HUB", "reports_clear", error = e)
            throw e
        }
    }

    /** Highest report id the user has seen on the Avances tab; drives the unread badge. */
    val seenReportId = MutableStateFlow(kv.get(SEEN_KEY)?.toLongOrNull() ?: 0L)

    fun markReportsSeen() {
        val top = reports.state.value.reports.firstOrNull()?.id ?: return
        if (top <= seenReportId.value) return
        seenReportId.value = top
        kv.putAll(mapOf(SEEN_KEY to top.toString()))
    }

    /** Set by the platform to show a system notification. */
    var notifier: ((List<Report>) -> Unit)? = null

    /** True while the feed is on screen: then new reports need no notification. */
    var viewingFeed = false

    /** A task tag tapped somewhere (a report); the task list opens that task. */
    val focusRef = MutableStateFlow<TaskRef?>(null)

    /** Set when the user opens the app from a report notification. */
    val openFeed = MutableStateFlow(false)

    private var foreground = false
    private var listener: Job? = null

    /** True while something (the Android listener service) keeps the process alive in the background. */
    var keepListening = false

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
                parseDbImageUrl(url)?.let { (kind, id, thumb) -> current.getValue(kind).image(id, thumb).bytes }
                    ?: JiraSource(http, settings.load().jira).download(url)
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

    fun acceptsPhotos(kind: SourceKind): Boolean = current[kind]?.acceptsPhotos == true

    /** Compiles and stores a photo on the task, then reloads its source so the gallery shows it. */
    suspend fun attachPhoto(item: TaskItem, upload: ImageUpload): TaskAttachment {
        val saved = current.getValue(item.source).attach(item.id, upload)
        store.refresh(item.source)
        return saved
    }

    suspend fun detachPhoto(item: TaskItem, attachment: TaskAttachment) {
        current.getValue(item.source).detach(item.id, attachment.id)
        imagesLock.withLock { images.keys.removeAll { it.endsWith(attachment.url) || it.endsWith(attachment.thumbnailUrl.orEmpty()) } }
        store.refresh(item.source)
    }

    /** Alarms the phone fires; [alarmHost] hands them to the OS scheduler. */
    val alarms = AlarmBoard(scope, { AlarmClient(http, macConfig()) })

    /** Set by the platform: schedules [Alarm]s with the OS and rings them. */
    var alarmHost: AlarmHost? = null

    /** Schedules an alarm through the hub (which computes its times) and hands it to the OS. */
    fun createAlarm(input: NewAlarm) {
        scope.launch {
            val saved = alarms.create(input)
            audit.record("HUB", "alarm_create", saved?.id ?: input.title, input.schedule ?: input.inSeconds?.let { "in ${it}s" } ?: "at=${input.at}", alarms.state.value.error?.let(::IllegalStateException))
            if (saved != null) syncAlarms()
        }
    }

    /** Removes one alarm; the OS forgets it at once, and gets it back only if the hub refuses. */
    fun deleteAlarm(id: String) {
        alarms.delete(id)
        alarmHost?.schedule(alarms.state.value.alarms)
        scope.launch { audit.record("HUB", "alarm_delete", id) }
    }

    /** Empties the whole queue, here and in the OS. */
    fun clearAlarms() {
        val n = alarms.state.value.alarms.size
        alarms.clear()
        alarmHost?.schedule(emptyList())
        scope.launch { audit.record("HUB", "alarm_clear", detail = "$n") }
    }

    fun onForeground() {
        foreground = true
        startListening()
    }

    fun onBackground() {
        foreground = false
        if (!keepListening) stopListening()
    }

    /**
     * Long-polls the hub's change counter: the moment Claude schedules an alarm or posts a report,
     * the phone syncs. Idempotent; one loop per process.
     */
    fun startListening() {
        if (listener?.isActive == true) return
        listener = scope.launch {
            var seen = 0L
            while (isActive) {
                val mac = macConfig()
                if (!mac.isComplete) {
                    delay(LISTEN_RETRY_MILLIS)
                    continue
                }
                try {
                    val version = AlarmClient(http, mac).changes(after = seen, waitSeconds = if (seen == 0L) 0 else LISTEN_WAIT_SECONDS)
                    if (version != seen) {
                        seen = version
                        syncAll()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The Mac may have a new address: look for it (at most once a minute) before waiting.
                    ensureMac()
                    delay(LISTEN_RETRY_MILLIS)
                }
            }
        }
    }

    fun stopListening() {
        listener?.cancel()
        listener = null
    }

    /** Pulls what changed: reports (and notifies), routines, and alarms (and schedules them). */
    suspend fun syncAll() {
        ensureMac()
        checkRemote()
        checkReports()
        routines.refresh()
        syncAlarms()
        syncMail()
    }

    suspend fun syncAlarms() {
        if (!macConfig().isComplete) return
        alarms.refresh()
        val st = alarms.state.value
        // Never let a failed read unschedule everything: only hand over a list the hub gave us.
        if (st.error == null) alarmHost?.schedule(st.alarms)
    }

    /** Called by the platform after an occurrence rang: tell the hub, then resync the queue. */
    suspend fun alarmFired(id: String, at: Long) {
        try {
            AlarmClient(http, macConfig()).fired(id, at)
            audit.record("PHONE", "alarm_fired", id, "at=$at")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            audit.record("PHONE", "alarm_fired", id, "at=$at", e)
        }
        syncAlarms()
    }

    /** One poll; notifies unless the user is already looking at the feed. Also used by the background worker. */
    suspend fun checkReports() {
        if (!macConfig().isComplete) return
        val fresh = reports.poll()
        if (fresh.isNotEmpty() && !(foreground && viewingFeed)) notifier?.invoke(fresh)
    }

    private suspend fun syncPhone() {
        val mac = macConfig()
        if (!mac.isComplete) return
        runCatching { PhoneSync(http, mac, phoneRaw, audit).sync() }
            .onFailure { audit.record("PHONE", "sync", error = it) }
    }

    private fun build(): Map<SourceKind, TaskSource> {
        val s = settings.load()
        return mapOf(
            SourceKind.JIRA to AuditedTaskSource(JiraSource(http, s.jira, compiler), audit),
            SourceKind.MAC to AuditedTaskSource(MacSource(http, macConfig()), audit),
            SourceKind.PHONE to phone,
        )
    }

    /** Saves settings, rebuilds the sources and records which fields changed (never their values). */
    suspend fun saveSettings(new: AppSettings) {
        val old = settings.load()
        settings.save(new)
        current = build()
        val changed = listOfNotNull(
            "jira_base_url".takeIf { old.jiraBaseUrl != new.jiraBaseUrl },
            "jira_email".takeIf { old.jiraEmail != new.jiraEmail },
            "jira_token".takeIf { old.jiraToken != new.jiraToken },
            "jira_project".takeIf { old.jiraProject != new.jiraProject },
            "jira_jql".takeIf { old.jiraJql != new.jiraJql },
            "mac_url".takeIf { old.macUrl != new.macUrl },
            "mac_token".takeIf { old.macToken != new.macToken },
            "remote_on".takeIf { old.remoteOn != new.remoteOn },
            "remote_link".takeIf { old.remoteUrl != new.remoteUrl || old.remoteKey != new.remoteKey },
        )
        audit.record("APP", "settings_saved", detail = "changed=${changed.joinToString()}")
        store.refreshAll()
        if (old.macToken != new.macToken || old.remoteOn != new.remoteOn) ensureMac()
    }
}

/** After a search that found nothing, the next one waits this long (each one probes the whole network). */
private const val MAC_SEARCH_PAUSE_MILLIS = 60_000L

/** The last pairing offer the user answered, so it is not asked again. */
private const val OFFER_HANDLED_KEY = "remote_offer_handled"
