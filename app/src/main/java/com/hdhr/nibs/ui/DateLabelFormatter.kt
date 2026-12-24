package com.hdhr.nibs.ui

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object DateLabelFormatter {
    private val DATE_FORMATTER = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
    private val TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

    fun formatHeader(localDateIso: String, today: LocalDate): String {
        val date = runCatching { LocalDate.parse(localDateIso) }.getOrNull() ?: return localDateIso
        return when (date) {
            today -> "Today"
            today.minusDays(1) -> "Yesterday"
            else -> date.format(DATE_FORMATTER)
        }
    }

    fun formatTime(epochMillis: Long, zoneId: ZoneId): String =
        Instant.ofEpochMilli(epochMillis).atZone(zoneId).toLocalTime().format(TIME_FORMATTER)

    fun formatFullDate(date: LocalDate): String = date.format(DATE_FORMATTER)

    fun formatLocalTime(time: java.time.LocalTime): String = time.format(TIME_FORMATTER)
}
