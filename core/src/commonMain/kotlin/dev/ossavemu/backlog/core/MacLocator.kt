package dev.ossavemu.backlog.core

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.coroutines.cancellation.CancellationException

/**
 * Finds the hub again when the router hands the Mac a new address. The saved URL tells which
 * network the Mac lives on (its /24); the other addresses there are probed, nearest to the old one
 * first, and only a hub that accepts this phone's token counts as found.
 */
class MacLocator(
    private val http: HttpClient,
    private val probeTimeoutMillis: Long = PROBE_TIMEOUT_MILLIS,
    private val batch: Int = PROBE_BATCH,
) {
    /**
     * True when the hub at [config] answers and accepts its token. Through the tunnel pass the
     * [remoteKey] and a longer [timeoutMillis]: the internet is slower than the Wi-Fi.
     */
    suspend fun answers(config: MacConfig, timeoutMillis: Long = probeTimeoutMillis, remoteKey: String? = null): Boolean =
        config.isComplete && probe(config.baseUrl, config.token, timeoutMillis, remoteKey)

    /**
     * The hub's base URL on the network of the saved address or of any of [nearby] (this phone's own
     * IPv4 addresses), or null when it is not there. A saved URL that is a name, not an IPv4, is only
     * used for its scheme and port.
     */
    suspend fun relocate(config: MacConfig, nearby: List<String> = emptyList()): String? {
        if (config.token.isBlank()) return null
        val saved = config.baseUrl.takeIf { it.isNotBlank() }?.let { runCatching { Url(it) }.getOrNull() }
        val template = saved ?: Url("http://0.0.0.0:$DEFAULT_PORT")
        val savedHost = saved?.host?.let(::ipv4)
        val networks = (listOfNotNull(savedHost) + nearby.mapNotNull(::ipv4)).distinctBy { it.take(3) }
        for (start in networks) {
            val (a, b, c, from) = start
            val skip = if (start == savedHost) from else -1
            val candidates = (1..254).filter { it != skip }.sortedBy { kotlin.math.abs(it - from) }
            for (chunk in candidates.chunked(batch)) {
                val found = coroutineScope {
                    chunk.map { last ->
                        async {
                            val base = URLBuilder(template).apply { host = "$a.$b.$c.$last" }.buildString().trimEnd('/')
                            base.takeIf { probe(it, config.token) }
                        }
                    }.awaitAll().firstOrNull { it != null }
                }
                if (found != null) return found
            }
        }
        return null
    }

    private fun ipv4(host: String): List<Int>? {
        val octets = host.split('.').map { it.toIntOrNull() ?: return null }
        return octets.takeIf { it.size == 4 && it.all { o -> o in 0..255 } }
    }

    private suspend fun probe(baseUrl: String, token: String, timeoutMillis: Long = probeTimeoutMillis, remoteKey: String? = null): Boolean = try {
        http.get(baseUrl.trimEnd('/') + "/v1/whoami") {
            bearerAuth(token)
            if (remoteKey != null) header(REMOTE_KEY_HEADER, remoteKey)
            timeout {
                connectTimeoutMillis = timeoutMillis
                requestTimeoutMillis = timeoutMillis * 2
                socketTimeoutMillis = timeoutMillis * 2
            }
        }.status.value == 200
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    companion object {
        /** A host on the same Wi-Fi answers in a few milliseconds; silence this long means nobody is there. */
        const val PROBE_TIMEOUT_MILLIS = 700L

        /** Probes in flight at once: the whole /24 takes about six rounds. */
        const val PROBE_BATCH = 48

        /** A probe through the Cloudflare tunnel: TLS and a round trip over the internet. */
        const val REMOTE_PROBE_MILLIS = 8_000L

        /** The hub's port when no address was ever saved. */
        const val DEFAULT_PORT = 8790
    }
}

/** The header that carries the second key on requests through the hub's tunnel. */
const val REMOTE_KEY_HEADER = "X-Hub-Remote-Key"

/** What a pairing link holds: the tunnel's address and the remote key. */
data class Pairing(val url: String, val key: String) {
    override fun toString() = "Pairing($url, key=***)"
}

/**
 * Reads the link the hub writes when its tunnel is up: `https://<name>.trycloudflare.com#k=<key>`.
 * Null when it is not an https link with a key.
 */
fun parsePairingLink(link: String): Pairing? {
    val url = runCatching { Url(link.trim()) }.getOrNull() ?: return null
    if (url.protocol.name != "https" || url.host.isBlank()) return null
    val key = url.fragment.split('&').firstOrNull { it.startsWith("k=") }?.removePrefix("k=")?.takeIf { it.length >= 24 } ?: return null
    val port = if (url.specifiedPort == 0 || url.specifiedPort == 443) "" else ":${url.specifiedPort}"
    return Pairing("https://${url.host}$port", key)
}
