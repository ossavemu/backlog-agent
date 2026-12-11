package dev.ossavemu.backlog.server

import dev.ossavemu.backlog.core.MacConfig
import dev.ossavemu.backlog.core.MacLocator
import dev.ossavemu.backlog.core.newHttpClient
import io.ktor.http.HttpStatusCode
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A hub that moved: the phone still has an old address on the same network and must find it. */
class MacLocatorTest {
    private val server = embeddedServer(CIO, port = 0, host = "127.0.0.1") {
        routing {
            get("/v1/whoami") {
                if (call.request.headers["Authorization"] == "Bearer right-token") call.respondText("{}") else call.respondText("", status = HttpStatusCode.Unauthorized)
            }
        }
    }
    private var port = 0
    private val locator = MacLocator(newHttpClient(), probeTimeoutMillis = 200)

    @BeforeTest
    fun start() {
        server.start(wait = false)
        port = runBlocking { server.engine.resolvedConnectors().first().port }
    }

    @AfterTest
    fun stop() = server.stop(0, 0)

    @Test
    fun findsTheHubAtItsNewAddressOnTheSameNetwork() = runBlocking {
        val moved = MacConfig("http://127.0.0.9:$port", "right-token")
        assertEquals("http://127.0.0.1:$port", locator.relocate(moved))
        assertTrue(locator.answers(MacConfig("http://127.0.0.1:$port", "right-token")))
    }

    @Test
    fun aHubThatRefusesTheTokenIsNotTakenForOurs() = runBlocking {
        assertNull(locator.relocate(MacConfig("http://127.0.0.9:$port", "wrong-token")))
        assertTrue(!locator.answers(MacConfig("http://127.0.0.1:$port", "wrong-token")))
    }

    @Test
    fun withoutAUsableSavedAddressItSearchesThePhonesOwnNetwork() = runBlocking {
        val noAddress = MacConfig("http://mac.local:$port", "right-token")
        assertEquals("http://127.0.0.1:$port", locator.relocate(noAddress, nearby = listOf("127.0.0.5")))
    }

    @Test
    fun namesAndIncompleteSettingsAreNotScanned() = runBlocking {
        assertNull(locator.relocate(MacConfig("http://mac.local:$port", "right-token")))
        assertNull(locator.relocate(MacConfig("", "")))
    }
}
