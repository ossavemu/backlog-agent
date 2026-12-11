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

private const val NOTIFIED_KEY = "reports_notified_id"
private const val SEEN_KEY = "reports_seen_id"
private const val LISTEN_WAIT_SECONDS = 25

/** Decoded images kept in memory: a few galleries plus the one open full screen. */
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

    val mail = MailCoordinator(scope, http, kv, db, audit) { macConfig() }

    val mailLog get() = mail.mailLog
    val mailVault get() = mail.mailVault
    val mailUnlocked get() = mail.mailUnlocked
    val macMailbox get() = mail.macMailbox
    val mailStyle get() = mail.mailStyle
    val learningStyle get() = mail.learningStyle
    val mailChat get() = mail.mailChat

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

    suspend fun unlockMail() = mail.unlockMail()

    suspend fun fetchMailKeys() = mail.fetchMailKeys()

    suspend fun learnMailStyle() = mail.learnMailStyle()

    /** Records a UI action that has no other trace (a copied prompt, a test ring). */
    fun recordAction(action: String, target: String? = null, detail: String? = null) {
        scope.launch { audit.record("APP", action, target, detail) }
    }

    fun lockMail() = mail.lockMail()

    fun forgetMailKeys() = mail.forgetMailKeys()

    suspend fun syncMail() = mail.syncMail()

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

    private val attachments = AttachmentCache(http, { current }, { settings.load().jira }) { store.refresh(it) }

    suspend fun image(url: String, maxSide: Int) = attachments.image(url, maxSide)

    fun acceptsPhotos(kind: SourceKind): Boolean = attachments.acceptsPhotos(kind)

    suspend fun attachPhoto(item: TaskItem, upload: ImageUpload): TaskAttachment = attachments.attachPhoto(item, upload)

    suspend fun detachPhoto(item: TaskItem, attachment: TaskAttachment) = attachments.detachPhoto(item, attachment)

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
