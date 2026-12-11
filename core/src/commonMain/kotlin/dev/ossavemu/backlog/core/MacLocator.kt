package dev.ossavemu.backlog.core

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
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
    /** True when the hub at [config] answers and accepts its token. */
    suspend fun answers(config: MacConfig): Boolean = config.isComplete && probe(config.baseUrl, config.token)

    /** The hub's new base URL on the same network, or null when it is not there (or the URL is a name, not an IPv4). */
    suspend fun relocate(config: MacConfig): String? {
        if (!config.isComplete) return null
        val url = runCatching { Url(config.baseUrl) }.getOrNull() ?: return null
        val octets = url.host.split('.').mapNotNull { it.toIntOrNull() }
        if (octets.size != 4 || octets.any { it !in 0..255 }) return null
        val (a, b, c, old) = octets
        val candidates = (1..254).filter { it != old }.sortedBy { kotlin.math.abs(it - old) }
        for (chunk in candidates.chunked(batch)) {
            val found = coroutineScope {
                chunk.map { last ->
                    async {
                        val base = URLBuilder(url).apply { host = "$a.$b.$c.$last" }.buildString().trimEnd('/')
                        base.takeIf { probe(it, config.token) }
                    }
                }.awaitAll().firstOrNull { it != null }
            }
            if (found != null) return found
        }
        return null
    }

    private suspend fun probe(baseUrl: String, token: String): Boolean = try {
        http.get(baseUrl.trimEnd('/') + "/v1/whoami") {
            bearerAuth(token)
            timeout {
                connectTimeoutMillis = probeTimeoutMillis
                requestTimeoutMillis = probeTimeoutMillis * 2
                socketTimeoutMillis = probeTimeoutMillis * 2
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
    }
}
