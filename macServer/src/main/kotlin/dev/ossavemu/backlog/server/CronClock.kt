package dev.ossavemu.backlog.server

import dev.ossavemu.backlog.core.cronProblem
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/**
 * Next moments a five-field cron fires, in [zone] (the Mac's), standard semantics: when both
 * day-of-month and day-of-week are restricted, either one matching is enough; 0 and 7 are Sunday.
 */
class CronClock(schedule: String, private val zone: ZoneId = ZoneId.systemDefault()) {
    private val minutes: Set<Int>
    private val hours: Set<Int>
    private val days: Set<Int>
    private val months: Set<Int>
    private val weekdays: Set<Int>
    private val anyDay: Boolean
    private val anyWeekday: Boolean

    init {
        require(cronProblem(schedule) == null) { cronProblem(schedule).orEmpty() }
        val f = schedule.trim().split(Regex("""\s+"""))
        minutes = expand(f[0], 0..59)
        hours = expand(f[1], 0..23)
        days = expand(f[2], 1..31)
        months = expand(f[3], 1..12)
        weekdays = expand(f[4], 0..7).map { it % 7 }.toSet()
        anyDay = f[2] == "*"
        anyWeekday = f[4] == "*"
    }

    /** Up to [count] moments strictly after [from], searching at most a year ahead. */
    fun next(from: Instant, count: Int = 5): List<Instant> {
        val out = mutableListOf<Instant>()
        var t = ZonedDateTime.ofInstant(from, zone).truncatedTo(ChronoUnit.MINUTES).plusMinutes(1)
        val limit = t.plusDays(366)
        while (out.size < count && t.isBefore(limit)) {
            when {
                t.monthValue !in months -> t = t.plusMonths(1).withDayOfMonth(1).withHour(0).withMinute(0)
                !dayMatches(t) -> t = t.plusDays(1).withHour(0).withMinute(0)
                t.hour !in hours -> t = t.plusHours(1).withMinute(0)
                t.minute !in minutes -> t = t.plusMinutes(1)
                else -> {
                    out += t.toInstant()
                    t = t.plusMinutes(1)
                }
            }
        }
        return out
    }

    private fun dayMatches(t: ZonedDateTime): Boolean {
        val dom = t.dayOfMonth in days
        val dow = (t.dayOfWeek.value % 7) in weekdays
        return when {
            anyDay && anyWeekday -> true
            anyDay -> dow
            anyWeekday -> dom
            else -> dom || dow
        }
    }

    private fun expand(field: String, range: IntRange): Set<Int> = field.split(',').flatMap { part ->
        val (base, step) = part.split('/').let { it[0] to (it.getOrNull(1)?.toInt() ?: 1) }
        val span = when {
            base == "*" -> range
            '-' in base -> base.substringBefore('-').toInt()..base.substringAfter('-').toInt()
            else -> base.toInt().let { if (step > 1) it..range.last else it..it }
        }
        span.step(step).toList()
    }.toSet()
}
