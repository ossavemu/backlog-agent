package dev.ossavemu.backlog.server

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.ossavemu.backlog.core.AuditLog
import dev.ossavemu.backlog.core.JiraConfig
import dev.ossavemu.backlog.core.JiraSource
import dev.ossavemu.backlog.core.NewTask
import dev.ossavemu.backlog.core.SourceKind
import dev.ossavemu.backlog.core.SqlTaskSource
import dev.ossavemu.backlog.core.newHttpClient
import dev.ossavemu.backlog.db.TaskDb
import dev.ossavemu.backlog.hub.HubDb
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import kotlinx.coroutines.Dispatchers
import java.io.File
import java.util.Properties

internal val MAC_SEED = listOf(
    NewTask("Revisar PRs abiertas", "Tarea de ejemplo guardada en el Mac."),
    NewTask("Dejar el Mac despierto para el control remoto", "Ver docs/REMOTE-CONTROL.md"),
)

fun main() {
    val env = loadEnv(File(".env"))
    val phoneToken = env["MAC_SERVER_TOKEN"].orEmpty()
    require(phoneToken.length >= 24) { "MAC_SERVER_TOKEN must be set in .env (24+ chars)" }
    val port = env["MAC_SERVER_PORT"]?.toIntOrNull() ?: 8790
    val dataDir = File(System.getProperty("user.home"), ".local/share/backlog-agent").apply { mkdirs() }
    val dbFile = env["MAC_DB_PATH"]?.takeIf { it.isNotBlank() }?.let(::File) ?: File(dataDir, "mac-tasks.db")
    val agentToken = env["AGENT_TOKEN"]?.takeIf { it.length >= 24 } ?: secretFile(File(dataDir, "agent-token"))

    val taskDb = TaskDb(JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}", Properties(), TaskDb.Schema))
    val hubDb = HubDb(JdbcSqliteDriver("jdbc:sqlite:${File(dataDir, "hub.db").absolutePath}", Properties(), HubDb.Schema))
    val images = JvmImageCompiler()
    val jiraConfig = JiraConfig(
        baseUrl = env["JIRA_BASE_URL"].orEmpty(),
        email = env["JIRA_EMAIL"].orEmpty(),
        apiToken = env["JIRA_API_TOKEN"].orEmpty(),
        project = env["JIRA_PROJECT"].orEmpty().ifBlank { "SCRUM" },
        jql = env["JIRA_JQL"].orEmpty().ifBlank { "assignee = currentUser() AND statusCategory != Done ORDER BY updated DESC" },
    )
    val hub = Hub(
        mac = SqlTaskSource(taskDb, SourceKind.MAC, Dispatchers.IO, MAC_SEED, compiler = images),
        jira = if (jiraConfig.isComplete) JiraSource(newHttpClient(), jiraConfig, images) else null,
        hubDb = hubDb,
        audit = AuditLog(taskDb, actor = "hub", io = Dispatchers.IO),
        callers = listOf(Caller(PHONE_APP, phoneToken), Caller(AGENT, agentToken)),
        io = Dispatchers.IO,
        images = images,
        mailKeys = MailKeyConfig.from(env)?.let { it::load },
        // On by default: reading mail needs only Claude Code signed in on this Mac. MAIL_MAILBOX=off disables it.
        mailbox = if (env["MAIL_MAILBOX"] == "off") null else ClaudeMailbox(model = env["MAIL_MAILBOX_MODEL"] ?: "haiku")::ask,
    )
    println("Mac task DB: ${dbFile.absolutePath}")
    println("Agent token file: ${File(dataDir, "agent-token").absolutePath} (value never printed)")
    println("Jira via hub: ${if (hub.jira != null) "on" else "off"}")
    println("Mail keys hand-off: ${if (hub.mailKeys != null) "on" else "off"}")
    println("Mailbox questions via Claude Code: ${if (hub.mailbox != null) "on" else "off"}")
    println("Listening on 0.0.0.0:$port")

    // Away from home: off unless HUB_TUNNEL=on. A second listener, on loopback only, serves the
    // Cloudflare quick tunnel; it also asks for the remote key. The pairing link (address + key)
    // goes to an owner-only file and is never printed.
    if (env["HUB_TUNNEL"] == "on") {
        val tunnelPort = env["HUB_TUNNEL_PORT"]?.toIntOrNull() ?: (port + 1)
        val key = secretFile(File(dataDir, "remote-key"))
        val gate = RemoteGate(key)
        val linkFile = File(dataDir, "remote-link")
        embeddedServer(CIO, port = tunnelPort, host = "127.0.0.1") {
            remoteGate(gate, hub.audit)
            hubModule(hub, lan = false)
        }.start(wait = false)
        QuickTunnel(tunnelPort) { url ->
            writePrivate(linkFile, pairingLink(url, key))
            // A paired phone on the home Wi-Fi picks up the new address on its next sync.
            hub.remote.value = RemoteLink(url, key)
            hub.bump()
            println("Tunnel up at a new address; pairing link saved to ${linkFile.absolutePath} (value never printed)")
        }.start()
        println("Tunnel listener on 127.0.0.1:$tunnelPort")
    }

    embeddedServer(CIO, port = port, host = "0.0.0.0") { hubModule(hub) }.start(wait = true)
}

/** Minimal KEY=VALUE reader; real environment variables win over the file. */
private fun loadEnv(file: File): Map<String, String> {
    val fromFile = if (file.exists()) {
        file.readLines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && "=" in it }
            .associate { it.substringBefore("=").trim() to it.substringAfter("=").trim() }
    } else emptyMap()
    return fromFile + System.getenv()
}
