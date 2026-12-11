package dev.ossavemu.backlog.ui

/** "hoy 14:32:05", "mañana 9:00" or "lun 15 dic 9:00", in the phone's time zone. */
expect fun localTimeLabel(millis: Long, now: Long): String

/** The next moment the phone's clock reads [hour]:[minute] (today, or tomorrow if it passed). */
expect fun nextLocalTime(hour: Int, minute: Int, now: Long): Long
