package dev.ossavemu.backlog.server

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.ossavemu.backlog.core.AuditLog
import dev.ossavemu.backlog.core.REMOTE_KEY_HEADER
import dev.ossavemu.backlog.core.SourceKind
import dev.ossavemu.backlog.core.SqlTaskSource
import dev.ossavemu.backlog.db.TaskDb
import dev.ossavemu.backlog.hub.HubDb
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import dev.ossavemu.backlog.core.AppJson
import dev.ossavemu.backlog.core.RemoteInfo
import io.ktor.client.request.header
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.Dispatchers
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val TOKEN = "phone-token-0123456789abcdef"
private const val KEY = "remote-key-0123456789abcdef"
private const val AGENT_TOKEN = "agent-token-0123456789abcdef"

/** The tunnel listener: the internet must bring the remote key as well as a caller's token. */
class RemoteAccessTest {
    private fun hub(): Hub {
        val taskDb = TaskDb(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), TaskDb.Schema))
        return Hub(
            mac = SqlTaskSource(taskDb, SourceKind.MAC, Dispatchers.IO, MAC_SEED, compiler = JvmImageCompiler()),
            jira = null,
            hubDb = HubDb(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), HubDb.Schema)),
            audit = AuditLog(taskDb, "hub", Dispatchers.IO),
            callers = listOf(Caller(PHONE_APP, TOKEN), Caller(AGENT, AGENT_TOKEN)),
            io = Dispatchers.IO,
        )
    }

    @Test
    fun tunnelCallsNeedTheKeyAndTheToken() = testApplication {
        val h = hub()
        application {
            remoteGate(RemoteGate(KEY), h.audit)
            hubModule(h)
        }
        assertEquals(HttpStatusCode.Unauthorized, client.get("/v1/whoami") { bearerAuth(TOKEN) }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/health").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/v1/whoami") { header(REMOTE_KEY_HEADER, KEY) }.status)
        val ok = client.get("/v1/whoami") {
            bearerAuth(TOKEN)
            header(REMOTE_KEY_HEADER, KEY)
        }
        assertEquals(HttpStatusCode.OK, ok.status)
    }

    @Test
    fun anAddressThatKeepsFailingIsShutOut() = testApplication {
        val h = hub()
        application {
            remoteGate(RemoteGate(KEY, maxFailures = 3), h.audit)
            hubModule(h)
        }
        repeat(3) {
            client.get("/v1/whoami") {
                header("CF-Connecting-IP", "203.0.113.7")
                header(REMOTE_KEY_HEADER, "wrong")
            }
        }
        val blocked = client.get("/v1/whoami") {
            header("CF-Connecting-IP", "203.0.113.7")
            header(REMOTE_KEY_HEADER, KEY)
            bearerAuth(TOKEN)
        }
        assertEquals(HttpStatusCode.TooManyRequests, blocked.status)
        val other = client.get("/v1/whoami") {
            header("CF-Connecting-IP", "198.51.100.4")
            header(REMOTE_KEY_HEADER, KEY)
            bearerAuth(TOKEN)
        }
        assertEquals(HttpStatusCode.OK, other.status)
    }

    @Test
    fun strikesCountWithinAWindowAndBlocksExpire() {
        var now = 0L
        val gate = RemoteGate(KEY, clock = { now }, maxFailures = 2, windowMillis = 1_000, blockMillis = 5_000)
        gate.fail("a")
        now = 2_000
        gate.fail("a")
        assertFalse(gate.blocked("a"), "a failure outside the window starts a new count")
        gate.fail("a")
        assertTrue(gate.blocked("a"))
        now = 8_000
        assertFalse(gate.blocked("a"), "the block ends")
        assertTrue(gate.keyOk(KEY))
        assertFalse(gate.keyOk(null))
    }

    @Test
    fun theComputerOffersPairingAndThePhoneReadsTheLinkAtHome() = testApplication {
        val h = hub()
        application { hubModule(h) }
        assertEquals(HttpStatusCode.NotFound, client.get("/v1/remote") { bearerAuth(TOKEN) }.status, "no tunnel yet")
        assertEquals(HttpStatusCode.Conflict, client.post("/v1/remote/offer") { bearerAuth(AGENT_TOKEN) }.status)

        h.remote.value = RemoteLink("https://x.trycloudflare.com", KEY)
        val before = h.changes.value
        assertEquals(HttpStatusCode.NoContent, client.post("/v1/remote/offer") { bearerAuth(AGENT_TOKEN) }.status)
        assertTrue(h.changes.value > before, "the phone is woken up")

        assertEquals(HttpStatusCode.Forbidden, client.get("/v1/remote") { bearerAuth(AGENT_TOKEN) }.status, "only the phone reads the key")
        val info = AppJson.decodeFromString(RemoteInfo.serializer(), client.get("/v1/remote") { bearerAuth(TOKEN) }.bodyAsText())
        assertEquals("https://x.trycloudflare.com", info.url)
        assertEquals(KEY, info.key)
        assertNotNull(info.offeredAt)

        assertEquals(HttpStatusCode.NoContent, client.delete("/v1/remote/offer") { bearerAuth(TOKEN) }.status)
        assertNull(h.remoteOffer.value)
    }

    @Test
    fun theTunnelNeverHandsOutItsOwnKey() = testApplication {
        val h = hub().apply { remote.value = RemoteLink("https://x.trycloudflare.com", KEY) }
        application {
            remoteGate(RemoteGate(KEY), h.audit)
            hubModule(h, lan = false)
        }
        val r = client.get("/v1/remote") {
            bearerAuth(TOKEN)
            header(REMOTE_KEY_HEADER, KEY)
        }
        assertEquals(HttpStatusCode.NotFound, r.status)
    }

    @Test
    fun theLinkCarriesTheKeyInTheFragment() {
        assertEquals("https://x.trycloudflare.com#k=$KEY", pairingLink("https://x.trycloudflare.com/", KEY))
    }
}
