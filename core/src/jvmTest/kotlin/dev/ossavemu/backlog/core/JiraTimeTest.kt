package dev.ossavemu.backlog.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class JiraTimeTest {
    @Test
    fun parsesJirasOffsetWithoutColon() {
        // 21:30 at -05:00 is 02:30 UTC the next day.
        assertEquals(kotlin.time.Instant.parse("2026-12-11T02:30:00Z").toEpochMilliseconds(), parseJiraTime("2026-12-10T21:30:00.000-0500"))
        assertEquals(kotlin.time.Instant.parse("2026-12-10T20:30:00Z").toEpochMilliseconds(), parseJiraTime("2026-12-10T21:30:00.000+0100"))
    }

    @Test
    fun garbageIsNullNotACrash() {
        assertNull(parseJiraTime("ayer"))
    }
}
