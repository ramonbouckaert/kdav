package io.bouckaert.kdav.fuse.client

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.temporal.ChronoField
import java.util.Locale

/** The format in which dates are sent. Java's own has only one digit for the first days of a month. */
private val format = formatter("EEE, dd MMM yyyy HH:mm:ss 'GMT'")

/** How HTTP writes a time, which is in [seconds] since the start of 1970. */
internal fun formatDate(seconds: Long): String = format.format(Instant.ofEpochSecond(seconds))

/** Seconds since the start of 1970, or null if this is not a date as HTTP writes it. */
internal fun parseDate(text: String): Long? =
    parse(text, DateTimeFormatter.RFC_1123_DATE_TIME) ?: oldFormats().firstNotNullOfOrNull { parse(text, it) }

private fun parse(text: String, format: DateTimeFormatter): Long? = try {
    Instant.from(format.parse(text)).epochSecond
} catch (_: DateTimeException) {
    null
}

/** The other two that every recipient has to understand (RFC 9110 section 5.6.7). Hardly any server has them. */
private fun oldFormats(): List<DateTimeFormatter> {
    // Two digits never stand for a year more than 50 years from now, but for the last one before that.
    val firstYear = LocalDate.now().minusYears(50)
    val withShortYear = DateTimeFormatterBuilder().appendPattern("EEEE, dd-MMM-")
        .appendValueReduced(ChronoField.YEAR, 2, 2, firstYear).appendPattern(" HH:mm:ss 'GMT'")
        .toFormatter(Locale.ENGLISH).withZone(ZoneOffset.UTC)
    return listOf(withShortYear, formatter("EEE MMM ppd HH:mm:ss yyyy"))
}

private fun formatter(pattern: String) =
    DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH).withZone(ZoneOffset.UTC)
