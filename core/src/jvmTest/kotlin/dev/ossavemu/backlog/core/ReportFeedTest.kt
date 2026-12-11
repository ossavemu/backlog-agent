package dev.ossavemu.backlog.core

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReportFeedTest {
    private class FakeHub {
        val reports = mutableListOf<Report>()
        var down = false
        val calls = mutableListOf<Long>()
        fun add(title: String, kind: ReportKind = ReportKind.PROGRESS) {
            reports += Report(reports.size + 1L, 1_000L * (reports.size + 1), "agent", kind, title, "")
        }
        suspend fun fetch(after: Long, limit: Int): List<Report> {
            calls += after
            if (down) throw TaskSourceException("Leer los avances falló: HTTP 503")
            return reports.filter { it.id > after }.sortedByDescending { it.id }.take(limit)
        }
    }

    private class Mark(var value: Long? = null)

    private fun feed(hub: FakeHub, mark: Mark) = ReportFeed(hub::fetch, { mark.value }, { mark.value = it })

    @Test
    fun freshInstallShowsHistoryButOnlyNewReportsRing() = runTest {
        val hub = FakeHub().apply { add("viejo 1"); add("viejo 2") }
        val mark = Mark()
        val feed = feed(hub, mark)
        assertEquals(emptyList(), feed.poll())
        assertEquals(listOf("viejo 2", "viejo 1"), feed.state.value.reports.map { it.title })

        hub.add("nuevo", ReportKind.DONE)
        assertEquals(listOf("nuevo"), feed.poll().map { it.title })
        assertEquals(listOf(0L, 2L), hub.calls)
        assertEquals(emptyList(), feed.poll())
    }

    @Test
    fun theVeryFirstReportRingsWhenTheHubStartedEmpty() = runTest {
        val hub = FakeHub()
        val mark = Mark()
        val feed = feed(hub, mark)
        feed.poll()
        hub.add("primero")
        assertEquals(listOf("primero"), feed.poll().map { it.title })
    }

    @Test
    fun anotherPollerSharingTheWatermarkDoesNotRingTwice() = runTest {
        val hub = FakeHub().apply { add("a") }
        val mark = Mark(0)
        val foreground = feed(hub, mark)
        val background = feed(hub, mark)
        assertEquals(1, foreground.poll().size)
        assertEquals(0, background.poll().size)
        assertEquals(1, background.state.value.reports.size)
    }

    @Test
    fun aFailedPollKeepsWhatWasShownAndReportsTheError() = runTest {
        val hub = FakeHub().apply { add("a") }
        val feed = feed(hub, Mark(0))
        feed.poll()
        hub.down = true
        assertEquals(emptyList(), feed.poll())
        assertEquals(listOf("a"), feed.state.value.reports.map { it.title })
        assertTrue(assertNotNull(feed.state.value.error).contains("503"))
        hub.down = false
        hub.add("b")
        assertEquals(listOf("b"), feed.poll().map { it.title })
        assertNull(feed.state.value.error)
    }

    @Test
    fun clearingEmptiesTheFeedAndNewReportsStillRing() = runTest {
        val hub = FakeHub().apply { add("a"); add("b") }
        val feed = feed(hub, Mark(0))
        feed.poll()
        feed.clear { hub.reports.clear() }
        assertEquals(emptyList(), feed.state.value.reports)
        assertEquals(emptyList(), feed.poll())
        hub.reports += Report(3, 3_000, "agent", ReportKind.DONE, "c", "")
        assertEquals(listOf("c"), feed.poll().map { it.title })
    }

    @Test
    fun aFailedClearKeepsTheFeed() = runTest {
        val hub = FakeHub().apply { add("a") }
        val feed = feed(hub, Mark(0))
        feed.poll()
        runCatching { feed.clear { throw TaskSourceException("HTTP 503") } }
        assertEquals(listOf("a"), feed.state.value.reports.map { it.title })
    }
}
