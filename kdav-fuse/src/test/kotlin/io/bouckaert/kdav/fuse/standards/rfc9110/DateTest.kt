package io.bouckaert.kdav.fuse.standards.rfc9110

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.client.WebDavClient
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

/** How HTTP writes dates (RFC 9110 section 5.6.7). */
class DateTest {
    /** The time of a new file if this [date] is in the answer, which is when the server has created it. */
    private fun read(date: String): Instant = FakeServer.always(FakeServer.empty(201, "Date: $date")).use {
        WebDavClient(it.url).create("/a").modified
    }

    /**
     * [Section 5.6.7](https://www.rfc-editor.org/rfc/rfc9110.html#section-5.6.7):
     *
     * > A recipient that parses a timestamp value in an HTTP field MUST accept all three HTTP-date formats.
     *
     * These are the examples of the RFC. All of them are the same time. The last one has a space instead of the first
     * digit of the day, which the second example of that format does not need.
     */
    @Test
    fun `5_6_7 all three formats are understood`() {
        for (date in listOf(
            "Sun, 06 Nov 1994 08:49:37 GMT", "Sunday, 06-Nov-94 08:49:37 GMT", "Sun Nov  6 08:49:37 1994",
        )) {
            assertEquals(Instant.parse("1994-11-06T08:49:37Z"), read(date), date)
        }
        assertEquals(Instant.parse("1994-11-16T08:49:37Z"), read("Wed Nov 16 08:49:37 1994"))
    }

    /**
     * [Section 5.6.7](https://www.rfc-editor.org/rfc/rfc9110.html#section-5.6.7):
     *
     * > Recipients of a timestamp value in rfc850-date format, which uses a two-digit year, MUST interpret a timestamp
     * > that appears to be more than 50 years in the future as representing the most recent year in the past that had
     * > the same last two digits.
     *
     * What this means depends on when the test runs, so it makes the dates itself. In 40 years is the future, and one
     * day more than 50 years from now is half a century ago instead.
     */
    @Test
    fun `5_6_7 a year with two digits is never far in the future`() {
        val format = DateTimeFormatter.ofPattern("EEEE, dd-MMM-yy", Locale.ENGLISH)
        val today = LocalDate.now(ZoneOffset.UTC)
        val tooFar = today.plusYears(50).plusDays(1)
        for (date in listOf(today, today.plusYears(40), today.minusYears(40), tooFar.minusYears(100))) {
            val expected = date.atStartOfDay().toInstant(ZoneOffset.UTC)
            assertEquals(expected, read("${format.format(date)} 00:00:00 GMT"), "$date")
        }
    }

    /**
     * [Section 5.6.7](https://www.rfc-editor.org/rfc/rfc9110.html#section-5.6.7):
     *
     * > When a sender generates a field that contains one or more timestamps defined as HTTP-date, the sender MUST
     * > generate those timestamps in the IMF-fixdate format.
     *
     * That format always has the same length, so the first days of a month have a zero before them.
     */
    @Test
    fun `5_6_7 dates are sent in the preferred format`() = FakeServer.agreeing().use {
        val client = WebDavClient(it.url)
        client.deleteFolder("/a", modified = Instant.ofEpochSecond(784111777, 999_999_999))
        client.deleteFolder("/a", modified = Instant.EPOCH)
        assertEquals(
            listOf<String?>("Sun, 06 Nov 1994 08:49:37 GMT", "Thu, 01 Jan 1970 00:00:00 GMT"),
            it.requests.map { request -> request["If-Unmodified-Since"] },
        )
    }
}
