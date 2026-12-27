package io.bouckaert.kdav.standards.rfc9110

import io.bouckaert.kdav.client.clientTest
import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * How headers are read, whichever they are (RFC 9110
 * [section 5](https://www.rfc-editor.org/rfc/rfc9110.html#section-5)).
 */
class HeaderTest {
    /**
     * [Section 5.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-5.1):
     *
     * > Field names are case-insensitive
     *
     * The requests go over a real connection, because some client libraries change the names. If the server overlooked
     * the first header, there would be the members of the folder too. If it overlooked the second, the file would be
     * replaced.
     */
    @Test
    fun `5_1 names of headers can be in any case`() = clientTest {
        expect(201, "PUT /a", body = "x")
        assertEquals(listOf("/"), expect(207, "PROPFIND /", "dEPTH: 0").multiStatus.hrefs)
        expect(412, "PUT /a", "if-none-match: *", body = "y")
    }

    /**
     * [Section 5.3](https://www.rfc-editor.org/rfc/rfc9110.html#section-5.3):
     *
     * > A recipient MAY combine multiple field lines within a field section that have the same field name into one
     * > field line, without changing the semantics of the message, by appending each subsequent field line value to the
     * > initial field line value in order, separated by a comma
     *
     * A proxy can do that, so a server has to treat both the same. Here the one that matters is in the second line.
     */
    @Test
    fun `5_3 a list can be in several headers`() = webDavTest {
        val etag = send("PUT", "/a", "x").headers["ETag"]!!
        val response = send("GET", "/a") { for (tag in listOf("\"other\"", etag)) headers.append("If-None-Match", tag) }
        assertEquals(304, response.status.value)
    }

    /**
     * [Section 5.6.1.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-5.6.1.2):
     *
     * > A recipient MUST parse and ignore a reasonable number of empty list elements
     *
     * Programs that put lists together can leave commas with nothing between them. This is tried with a list of HTTP,
     * with the times of a lock from WebDAV, and with preferences.
     */
    @Test
    fun `5_6_1_2 empty elements of a list are ignored`() = webDavTest {
        val etag = send("PUT", "/a", "x").headers["ETag"]!!
        for (list in listOf(", $etag", "$etag,", "\"other\" , ,,$etag,")) {
            assertEquals(304, status("GET", "/a", "If-None-Match" to list), list)
            assertEquals(200, status("GET", "/a", "If-Match" to list), list)
        }
        assertEquals(60, activeLocks(lock("/a", "Timeout" to ",, Second-60,")).single().seconds)
        val minimal = send("PROPFIND", "/") { headers["Prefer"] = ", ,return=minimal," }
        assertEquals("return=minimal", minimal.headers["Preference-Applied"])
    }
}
