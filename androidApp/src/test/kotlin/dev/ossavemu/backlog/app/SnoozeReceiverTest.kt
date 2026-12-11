package dev.ossavemu.backlog.app

import java.util.Calendar
import kotlin.test.Test
import kotlin.test.assertEquals

class SnoozeReceiverTest {

    private fun at(day: Int, hour: Int): Long = Calendar.getInstance().apply {
        set(2026, Calendar.JANUARY, day, hour, 0, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    @Test
    fun tomorrowNineIsTodayWhenNineHasNotPassed() {
        assertEquals(at(5, 9), SnoozeReceiver.tomorrowNine(at(5, 8)))
    }

    @Test
    fun tomorrowNineRollsToNextDayAfterNine() {
        assertEquals(at(6, 9), SnoozeReceiver.tomorrowNine(at(5, 10)))
        assertEquals(at(6, 9), SnoozeReceiver.tomorrowNine(at(5, 9)))
    }
}
