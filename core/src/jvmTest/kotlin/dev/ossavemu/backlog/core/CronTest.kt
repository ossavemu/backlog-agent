package dev.ossavemu.backlog.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class CronTest {
    @Test
    fun acceptsTheShapesTheAppOffers() {
        listOf("*/15 * * * *", "0 * * * *", "0 9 * * *", "0 9 * * 1-5", "30 8 * * 1", "0 9,18 * * *", "5 4 1 */2 0").forEach {
            assertNull(cronProblem(it), it)
        }
    }

    @Test
    fun rejectsWrongFieldCountsRangesAndNames() {
        listOf("* * * *", "60 * * * *", "0 24 * * *", "0 9 0 * *", "0 9 * 13 *", "0 9 * * 8", "0 9 * * MON", "@daily").forEach {
            assertNotNull(cronProblem(it), it)
        }
    }

    @Test
    fun describesCommonSchedulesInSpanish() {
        assertEquals("Cada 15 min", describeCron("*/15 * * * *"))
        assertEquals("Todos los días a las 09:00", describeCron("0 9 * * *"))
        assertEquals("De lunes a viernes a las 08:30", describeCron("30 8 * * 1-5"))
        assertEquals("Los lunes a las 09:00", describeCron("0 9 * * 1"))
        assertEquals("5 4 1 */2 0", describeCron("5 4 1 */2 0"))
    }
}
