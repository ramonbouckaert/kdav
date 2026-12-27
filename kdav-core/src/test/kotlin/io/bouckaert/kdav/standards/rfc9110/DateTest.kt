package io.bouckaert.kdav.standards.rfc9110

import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.HttpResponse
import java.nio.file.attribute.FileTime
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit.SECONDS
import java.util.Locale
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.setLastModifiedTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * How dates are written in headers (RFC 9110
 * [section 5.6.7](https://www.rfc-editor.org/rfc/rfc9110.html#section-5.6.7)), and what they may say. That every answer
 * has a `Date`, and that all dates are in the preferred format, is checked for each request of any test
 * (`checkAnswer`).
 */
class DateTest {
    /** The time in the header with this [name], in the only format that a server may send. */
    private fun HttpResponse.date(name: String): Instant =
        Instant.from(DateTimeFormatter.RFC_1123_DATE_TIME.parse(headers[name]!!))

    /**
     * [Section 5.6.7](https://www.rfc-editor.org/rfc/rfc9110.html#section-5.6.7):
     *
     * > A recipient that parses a timestamp value in an HTTP field MUST accept all three HTTP-date formats.
     *
     * The three values are the examples of the RFC, and all mean the same second. The file is given just that time. So
     * it was not modified after it, but would have been after any earlier time. The time is one second earlier for the
     * second group, and then the file has been modified. So the dates are not only accepted, but also read correctly.
     *
     * The time in an upload is read the same way. It is what clients send that want to keep the time of a file.
     */
    @Test
    fun `5_6_7 all three formats are understood`() = webDavTest {
        send("PUT", "/a", "x")
        val time = Instant.parse("1994-11-06T08:49:37Z")
        directory.resolve("a").setLastModifiedTime(FileTime.from(time))
        val formats = listOf(
            "Sun, 06 Nov 1994 08:49:37 GMT", "Sunday, 06-Nov-94 08:49:37 GMT", "Sun Nov  6 08:49:37 1994",
        )
        for (date in formats) {
            assertEquals(304, status("GET", "/a", "If-Modified-Since" to date), date)
            assertEquals(200, status("GET", "/a", "If-Unmodified-Since" to date), date)
            val earlier = date.replace(":37", ":36")
            assertEquals(200, status("GET", "/a", "If-Modified-Since" to earlier), earlier)
            assertEquals(412, status("GET", "/a", "If-Unmodified-Since" to earlier), earlier)

            assertEquals(201, status("PUT", "/b", "Date" to date, body = "x"))
            assertEquals(time, directory.resolve("b").getLastModifiedTime().toInstant().truncatedTo(SECONDS), date)
            send("DELETE", "/b")
        }
    }

    /**
     * [Section 5.6.7](https://www.rfc-editor.org/rfc/rfc9110.html#section-5.6.7):
     *
     * > Recipients of a timestamp value in rfc850-date format, which uses a two-digit year, MUST interpret a timestamp
     * > that appears to be more than 50 years in the future as representing the most recent year in the past that had
     * > the same last two digits.
     *
     * A year of 49 years from now is really in the future, so a file of today is older than that. But the two digits of
     * 51 years from now stand for a year 49 years ago, and the file is younger.
     */
    @Test
    fun `5_6_7 a year of two digits is at most 50 years from now`() = webDavTest {
        send("PUT", "/a", "x")
        val format = DateTimeFormatter.ofPattern("EEEE, dd-MMM-yy HH:mm:ss 'GMT'", Locale.ENGLISH)
        val now = ZonedDateTime.now(ZoneOffset.UTC)
        val future = now.plusYears(49).format(format)
        assertEquals(200, status("GET", "/a", "If-Unmodified-Since" to future), future)
        val past = now.minusYears(49).format(format)
        assertEquals(412, status("GET", "/a", "If-Unmodified-Since" to past), past)
    }

    /**
     * [Section 8.8.2.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.8.2.1):
     *
     * > An origin server with a clock (as defined in Section 5.6.7) MUST NOT generate a Last-Modified date that is
     * > later than the server's time of message origination (Date, Section 6.6.1). If the last modification time is
     * > derived from implementation-specific metadata that evaluates to some time in the future, according to the
     * > origin server's clock, then the origin server MUST replace that value with the message origination date.
     *
     * The file has a time of tomorrow, for example because it was copied from a computer with a wrong clock. A cache
     * that took this for the truth would keep an old copy for a day. PROPFIND has the same date in a property.
     */
    @Test
    fun `8_8_2_1 no file was modified in the future`() = webDavTest {
        send("PUT", "/a", "x")
        directory.resolve("a").setLastModifiedTime(FileTime.from(Instant.now() + Duration.ofDays(1)))
        for (method in listOf("GET", "HEAD")) {
            val response = send(method, "/a")
            val age = Duration.between(response.date("Last-Modified"), response.date("Date"))
            assertTrue(age in Duration.ZERO..Duration.ofSeconds(5), "$method: $age")
        }
        val property = propfind("/a").value("/a", "getlastmodified")
        assertTrue(Instant.from(DateTimeFormatter.RFC_1123_DATE_TIME.parse(property)) <= Instant.now(), property)
    }
}
