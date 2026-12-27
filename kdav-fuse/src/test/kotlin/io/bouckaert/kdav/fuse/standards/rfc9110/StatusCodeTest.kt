package io.bouckaert.kdav.fuse.standards.rfc9110

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.assertFails
import io.bouckaert.kdav.fuse.client.Login
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.file.Failure
import kotlin.test.Test
import kotlin.test.assertEquals

/** What the client makes of status codes (RFC 9110 section 15). Those of WebDAV are in the tests of RFC 4918. */
class StatusCodeTest {
    /**
     * [Section 15](https://www.rfc-editor.org/rfc/rfc9110.html#section-15):
     *
     * > However, a client MUST understand the class of any status code, as indicated by the first digit, and treat an
     * > unrecognized status code as being equivalent to the x00 status code of that class. ... A client that receives a
     * > response with an invalid status code SHOULD process the response as if it had a 5xx (Server Error) status code.
     *
     * What starts with a 2 is a success, and all the rest is an error, for which programs have no better word if the
     * code is unknown. 471 is the example of the RFC. The last two are not valid.
     */
    @Test
    fun `15 the first digit of an unknown code counts`() {
        for (status in listOf(200, 204, 219, 299)) {
            FakeServer.always(FakeServer.empty(status)).use { WebDavClient(it.url).delete("/a") }
        }
        for (status in listOf(300, 400, 471, 499, 500, 599, 600, 999)) {
            FakeServer.always(FakeServer.empty(status)).use {
                assertFails(Failure.InputOutput) { WebDavClient(it.url).delete("/a") }
            }
        }
    }

    /**
     * [Section 15.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.2):
     *
     * > A client MUST be able to parse one or more 1xx responses received prior to a final response, even if the client
     * > does not expect one. A user agent MAY ignore unexpected 1xx responses.
     *
     * There are three before the real answer, one of them with a header and one with an unknown code. The connection
     * has to be good for another request after that.
     */
    @Test
    fun `15_2 there can be responses before the final one`() {
        val before = listOf("102 Processing", "103 Early Hints\r\nLink: </style.css>", "199 Unknown")
            .joinToString("") { "HTTP/1.1 $it\r\n\r\n" }.toByteArray()
        FakeServer { request, output ->
            output.write(before + FakeServer.text(FakeServer.found(request.target)))
            true
        }.use {
            val client = WebDavClient(it.url)
            client.find("/a")
            client.find("/b")
            assertEquals(listOf("PROPFIND /a", "PROPFIND /b"), it.requests.map { request -> "$request" })
            assertEquals(1, it.connectionCount)
        }
    }

    /**
     * [Section 15.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.4):
     *
     * > If a Location header field (Section 10.2.2) is provided, the user agent MAY automatically redirect its request
     * > to the URI referenced by the Location field value, even if the specific status code is not understood.
     *
     * The client does not. kdav sends redirects only for links, and the client asks it not to. What another server says
     * must not lead the client away with a request that changes something, or with a login. So all of these are errors,
     * and the other server never hears of it.
     */
    @Test
    fun `15_4 a redirect is an error`() = FakeServer.agreeing().use { other ->
        for (status in listOf(301, 302, 303, 307, 308, 399)) {
            FakeServer.always(FakeServer.empty(status, "Location: ${other.url}/a")).use {
                val client = WebDavClient(it.url, Login("alice", "secret", isSecure = false))
                assertFails(Failure.InputOutput) { client.find("/a") }
                assertFails(Failure.InputOutput) { client.delete("/a") }
                assertEquals(2, it.requests.size)
            }
        }
        assertEquals(emptyList(), other.requests)
    }
}
