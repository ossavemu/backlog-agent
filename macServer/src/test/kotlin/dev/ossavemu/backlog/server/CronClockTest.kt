package dev.ossavemu.backlog.server

import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals

class CronClockTest {
    private val zone = ZoneId.of("America/Bogota")
    private fun at(s: String) = LocalDateTime.parse(s).atZone(zone).toInstant()
    private fun next(cron: String, from: String, n: Int = 3) = CronClock(cron, zone).next(at(from), n).map { it.atZone(zone).toLocalDateTime().toString() }

    @Test
    fun weeklyReminderOnMondaysAtNine() {
        // 2026-12-10 is a Thursday.
        assertEquals(listOf("2026-12-14T09:00", "2026-12-21T09:00"), next("0 9 * * 1", "2026-12-10T10:00", 2))
    }

    @Test
    fun everyFifteenMinutesIsStrictlyAfterNow() {
        assertEquals(listOf("2026-12-10T10:15", "2026-12-10T10:30", "2026-12-10T10:45"), next("*/15 * * * *", "2026-12-10T10:00"))
    }

    @Test
    fun weekdaysSkipTheWeekendAndSundayIsZeroOrSeven() {
        assertEquals(listOf("2026-12-11T08:30", "2026-12-14T08:30"), next("30 8 * * 1-5", "2026-12-10T09:00", 2))
        assertEquals(next("0 12 * * 0", "2026-12-10T00:00", 2), next("0 12 * * 7", "2026-12-10T00:00", 2))
    }

    @Test
    fun dayOfMonthOrDayOfWeekWhenBothAreSet() {
        // The 15th (a Tuesday) or any Friday.
        assertEquals(listOf("2026-12-11T07:00", "2026-12-15T07:00", "2026-12-18T07:00"), next("0 7 15 * 5", "2026-12-10T08:00"))
    }
}
