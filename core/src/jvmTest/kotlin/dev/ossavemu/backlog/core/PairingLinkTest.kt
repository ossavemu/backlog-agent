package dev.ossavemu.backlog.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

private const val KEY = "remote-key-0123456789abcdef"

class PairingLinkTest {
    @Test
    fun readsTheAddressAndTheKey() {
        assertEquals(Pairing("https://quiet-river-ab12.trycloudflare.com", KEY), parsePairingLink("  https://quiet-river-ab12.trycloudflare.com/#k=$KEY \n"))
    }

    @Test
    fun refusesLinksWithoutHttpsOrKey() {
        assertNull(parsePairingLink("http://quiet-river-ab12.trycloudflare.com#k=$KEY"))
        assertNull(parsePairingLink("https://quiet-river-ab12.trycloudflare.com"))
        assertNull(parsePairingLink("https://quiet-river-ab12.trycloudflare.com#k=short"))
        assertNull(parsePairingLink("not a link"))
    }

    @Test
    fun neverShowsTheKey() {
        assertFalse(KEY in Pairing("https://x.trycloudflare.com", KEY).toString())
    }
}
