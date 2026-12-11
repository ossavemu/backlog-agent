package dev.ossavemu.backlog.ui

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val ES = Locale.forLanguageTag("es")
private val SECONDS = DateTimeFormatter.ofPattern("H:mm:ss", ES)
private val MINUTES = DateTimeFormatter.ofPattern("H:mm", ES)
private val DAY = DateTimeFormatter.ofPattern("EEE d MMM H:mm", ES)

actual fun localTimeLabel(millis: Long, now: Long): String {
    val zone = ZoneId.systemDefault()
    val t = Instant.ofEpochMilli(millis).atZone(zone)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return when (t.toLocalDate()) {
        today -> "hoy " + (if (millis - now < 3_600_000) SECONDS else MINUTES).format(t)
        today.plusDays(1) -> "mañana " + MINUTES.format(t)
        else -> DAY.format(t).replace(".", "")
    }
}

actual fun nextLocalTime(hour: Int, minute: Int, now: Long): Long {
    val zone = ZoneId.systemDefault()
    val base = Instant.ofEpochMilli(now).atZone(zone)
    var t = base.with(LocalTime.of(hour, minute))
    if (!t.isAfter(base)) t = t.plusDays(1)
    return t.toInstant().toEpochMilli()
}
