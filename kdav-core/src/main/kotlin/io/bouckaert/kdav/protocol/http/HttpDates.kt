package io.bouckaert.kdav.protocol.http

import io.ktor.http.fromHttpToGmtDate
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.temporal.ChronoField
import java.util.Locale

/** The time in an HTTP header, or null if it is invalid. */
internal fun parseHttpDate(text: String): Instant? =
    parse { Instant.ofEpochMilli(text.fromHttpToGmtDate().timestamp) }
        ?: oldFormats().firstNotNullOfOrNull { parse { Instant.from(it.parse(text)) } }

private fun parse(date: () -> Instant): Instant? = runCatching(date).getOrNull()

/** The other two that every recipient has to understand (RFC 9110 section 5.6.7). Hardly any client has them. */
private fun oldFormats(): List<DateTimeFormatter> {
    // Two digits never stand for a year more than 50 years from now, but for the last one before that.
    val firstYear = LocalDate.now().minusYears(50)
    val withShortYear = DateTimeFormatterBuilder().appendPattern("EEEE, dd-MMM-")
        .appendValueReduced(ChronoField.YEAR, 2, 2, firstYear).appendPattern(" HH:mm:ss 'GMT'")
    val withoutZone = DateTimeFormatterBuilder().appendPattern("EEE MMM ppd HH:mm:ss yyyy")
    return listOf(withShortYear, withoutZone).map { it.toFormatter(Locale.ENGLISH).withZone(ZoneOffset.UTC) }
}
