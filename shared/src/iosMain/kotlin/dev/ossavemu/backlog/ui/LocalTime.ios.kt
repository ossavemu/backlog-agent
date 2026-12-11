package dev.ossavemu.backlog.ui

import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarUnitDay
import platform.Foundation.NSCalendarUnitMonth
import platform.Foundation.NSCalendarUnitYear
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.timeIntervalSince1970

private fun date(millis: Long) = NSDate.dateWithTimeIntervalSince1970(millis / 1000.0)

private fun format(d: NSDate, pattern: String): String = NSDateFormatter().apply {
    locale = NSLocale(localeIdentifier = "es")
    dateFormat = pattern
}.stringFromDate(d)

actual fun localTimeLabel(millis: Long, now: Long): String {
    val cal = NSCalendar.currentCalendar
    val d = date(millis)
    return when {
        cal.isDateInToday(d) -> "hoy " + format(d, if (millis - now < 3_600_000) "H:mm:ss" else "H:mm")
        cal.isDateInTomorrow(d) -> "mañana " + format(d, "H:mm")
        else -> format(d, "EEE d MMM H:mm").replace(".", "")
    }
}

actual fun nextLocalTime(hour: Int, minute: Int, now: Long): Long {
    val cal = NSCalendar.currentCalendar
    val comps = cal.components(NSCalendarUnitYear or NSCalendarUnitMonth or NSCalendarUnitDay, date(now))
    comps.hour = hour.toLong()
    comps.minute = minute.toLong()
    val today = cal.dateFromComponents(comps) ?: return now
    val t = (today.timeIntervalSince1970 * 1000).toLong()
    return if (t > now) t else t + 24 * 3600 * 1000L
}
