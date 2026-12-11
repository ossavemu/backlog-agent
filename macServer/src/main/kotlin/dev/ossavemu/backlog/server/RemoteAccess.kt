package dev.ossavemu.backlog.server

import dev.ossavemu.backlog.core.AuditLog
import dev.ossavemu.backlog.core.REMOTE_KEY_HEADER
import dev.ossavemu.backlog.core.TaskSourceException
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.response.respondText
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Guards the hub's tunnel listener. Everything that reaches it came from the internet, so besides
 * the caller's token it needs the remote key, and an address that keeps failing is shut out a while.
 */
class RemoteGate(
    private val key: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxFailures: Int = 5,
    private val windowMillis: Long = 10 * 60_000L,
    private val blockMillis: Long = 15 * 60_000L,
) {
    private class Strikes(val since: Long, val count: Int, val blockedUntil: Long)

    private val strikes = ConcurrentHashMap<String, Strikes>()

    fun keyOk(given: String?): Boolean = given != null && MessageDigest.isEqual(given.toByteArray(), key.toByteArray())

    fun blocked(client: String): Boolean = (strikes[client]?.blockedUntil ?: 0L) > clock()

    fun fail(client: String) {
        val now = clock()
        strikes.compute(client) { _, old ->
            val fresh = old == null || now - old.since > windowMillis
            val count = if (fresh) 1 else old.count + 1
            Strikes(
                since = if (fresh) now else old.since,
                count = count,
                blockedUntil = if (count >= maxFailures) now + blockMillis else (old?.blockedUntil ?: 0L),
            )
        }
    }
}

/**
 * Puts [gate] in front of every call. The client is the address Cloudflare saw
 * (CF-Connecting-IP): only cloudflared, on this Mac, can reach the tunnel listener.
 */
fun Application.remoteGate(gate: RemoteGate, audit: AuditLog) {
    intercept(ApplicationCallPipeline.Plugins) {
        val client = call.request.headers["CF-Connecting-IP"] ?: call.request.local.remoteAddress
        if (gate.blocked(client)) {
            call.respondText("Too many failed attempts; try later", status = HttpStatusCode.TooManyRequests)
            finish()
            return@intercept
        }
        if (!gate.keyOk(call.request.headers[REMOTE_KEY_HEADER])) {
            gate.fail(client)
            audit.record("HUB", "remote_key_failed", detail = client, error = TaskSourceException("bad remote key"))
            call.respondText("", status = HttpStatusCode.Unauthorized)
            finish()
            return@intercept
        }
        proceed()
        if (call.response.status() == HttpStatusCode.Unauthorized) gate.fail(client)
    }
}

/** The link the phone pastes to pair: the tunnel's address, with the remote key in the fragment. */
fun pairingLink(url: String, key: String) = "${url.trimEnd('/')}#k=$key"

/** Reads a secret from [file], creating it (owner-only, 0600) on first run. */
fun secretFile(file: File): String {
    if (!file.exists()) {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        file.writeText(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes))
        Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------"))
    }
    return file.readText().trim()
}

/** Writes [text] to [file], readable by the owner only. */
fun writePrivate(file: File, text: String) {
    if (!file.exists()) {
        file.createNewFile()
        Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------"))
    }
    file.writeText(text)
}

/**
 * A Cloudflare quick tunnel (no account) to the local [port]. Cloudflare picks a new
 * trycloudflare.com address each time cloudflared starts; [onUrl] receives it. When cloudflared
 * exits it is started again, waiting longer after each quick failure.
 */
class QuickTunnel(private val port: Int, private val onUrl: (String) -> Unit) {
    @Volatile private var process: Process? = null
    @Volatile private var stopped = false

    fun start() {
        Runtime.getRuntime().addShutdownHook(thread(start = false) { stop() })
        thread(name = "quick-tunnel", isDaemon = true) {
            var pause = MIN_PAUSE_MILLIS
            while (!stopped) {
                val started = System.currentTimeMillis()
                runCatching { runOnce() }.onFailure { println("Tunnel: cloudflared failed to start (${it.message})") }
                if (stopped) break
                if (System.currentTimeMillis() - started > HEALTHY_RUN_MILLIS) pause = MIN_PAUSE_MILLIS
                println("Tunnel: cloudflared stopped; restarting in ${pause / 1000} s")
                Thread.sleep(pause)
                pause = (pause * 2).coerceAtMost(MAX_PAUSE_MILLIS)
            }
        }
    }

    fun stop() {
        stopped = true
        process?.destroy()
    }

    private fun runOnce() {
        val p = ProcessBuilder("cloudflared", "tunnel", "--no-autoupdate", "--url", "http://127.0.0.1:$port")
            .redirectErrorStream(true)
            .start()
        process = p
        var lastError: String? = null
        p.inputStream.bufferedReader().useLines { lines ->
            lines.forEach { line ->
                TUNNEL_URL.find(line)?.let { onUrl(it.value) }
                if (" ERR " in line) lastError = line.substringAfter(" ERR ").take(200)
            }
        }
        p.waitFor()
        lastError?.let { println("Tunnel: cloudflared said: $it") }
    }

    private companion object {
        val TUNNEL_URL = Regex("https://[a-z0-9-]+\\.trycloudflare\\.com")
        const val MIN_PAUSE_MILLIS = 5_000L
        const val MAX_PAUSE_MILLIS = 5 * 60_000L
        const val HEALTHY_RUN_MILLIS = 10 * 60_000L
    }
}
