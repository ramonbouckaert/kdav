package io.bouckaert.kdav

import java.time.Duration
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Checks what RFC 9110 demands of every answer, whatever the test that has asked for it is about. [headers] returns all
 * values of a header.
 *
 * - [Section 6.6.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-6.6.1): there is a `Date`, which is now
 * - [Section 8.6](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.6): a 204 has no `Content-Length`
 * - [Section 8.8.2.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.8.2.1): nothing was modified in the future
 * - [Section 10.2.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-10.2.1): a 405 says which methods are allowed
 * - [Section 11.6.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-11.6.1): a 401 says how to log in
 * - [Section 14.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-14.4): a 206 has a `Content-Range`
 *
 * A date in another format than the preferred one would be an error here too
 * ([section 5.6.7](https://www.rfc-editor.org/rfc/rfc9110.html#section-5.6.7)).
 */
fun checkAnswer(status: Int, headers: (String) -> List<String>) {
    val date = httpDate(headers("Date").single())
    assertTrue(Duration.between(date, ZonedDateTime.now()).abs() < Duration.ofMinutes(1), "Date: $date")
    for (modified in headers("Last-Modified")) assertTrue(httpDate(modified) <= date, "$modified is after $date")
    when (status) {
        204 -> assertEquals(emptyList(), headers("Content-Length"))
        206 -> assertEquals(1, headers("Content-Range").size)
        401 -> assertNotEquals(emptyList(), headers("WWW-Authenticate"))
        405 -> assertNotEquals(emptyList(), headers("Allow"))
    }
}

private fun httpDate(text: String) = ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME)
