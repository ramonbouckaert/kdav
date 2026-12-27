package io.bouckaert.kdav.fuse.standards.rfc9110

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.client.Login
import io.bouckaert.kdav.fuse.client.Place
import io.bouckaert.kdav.fuse.client.WebDavClient
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What is in the headers of all requests and responses (RFC 9110). */
class FieldTest {
    /**
     * [Section 5.6.1.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-5.6.1.2):
     *
     * > A recipient MUST parse and ignore a reasonable number of empty list elements: enough to handle common mistakes
     * > by senders that merge values, but not so much that they could be used as a denial-of-service mechanism.
     *
     * There are two headers with lists that the client has to understand: what the server can do, and how to log in.
     */
    @Test
    fun `5_6_1_2 empty elements in a list do not matter`() = FakeServer.answering {
        if (it["Authorization"] == null) {
            val challenge = ", ,Digest realm=\"a\",, nonce=\"b\", ,qop=\",auth,,\",, Other a=b,"
            FakeServer.empty(401, "WWW-Authenticate: $challenge")
        } else {
            FakeServer.empty(200, "DAV: ,1,, ,sabredav-partialupdate,,")
        }
    }.use {
        assertTrue(WebDavClient(it.url, Login("alice", "secret", isSecure = false)).canChangeParts())
    }

    /**
     * [Section 7.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-7.2):
     *
     * > A user agent MUST generate a Host header field in a request unless it sends that information as an ":authority"
     * > pseudo-header field.
     *
     * One server can have several names, and only this says which one is meant. A proxy like nginx needs it to find
     * kdav.
     */
    @Test
    fun `7_2 every request has a host`() = FakeServer.agreeing().use {
        val client = WebDavClient(it.url)
        client.find("/")
        client.create("/a")
        client.write("/a", Place.End, ByteBuffer.allocate(1), null)
        for (request in it.requests) assertEquals("127.0.0.1:${it.url.port}", request["Host"], "$request")
    }

    /**
     * [Section 8.6](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.6):
     *
     * > Since there is no predefined limit to the length of content, a recipient MUST anticipate potentially large
     * > decimal numerals and prevent parsing errors due to integer conversion overflows or precision loss due to
     * > integer conversion
     *
     * The file has five terabytes, and a program reads its end. After that, the server claims to send more than fits in
     * 64 bits. That has to be an error, and not a small number.
     */
    @Test
    fun `8_6 numbers can be large`() {
        val size = 5_000_000_000_005
        FakeServer.always(FakeServer.found("/a", "<getcontentlength>$size</getcontentlength>")).use {
            assertEquals(size, WebDavClient(it.url).find("/a").size)
        }
        fun read(range: String, length: String): String {
            val answer = "HTTP/1.1 206 Partial Content\nContent-Range: bytes $range\nContent-Length: $length\n\nhello"
            return FakeServer.always(answer).use {
                val memory = ByteBuffer.allocate(5)
                val part = WebDavClient(it.url).read("/a", null, size - 5, memory)
                assertEquals("bytes=5000000000000-5000000000004", it.requests.single()["Range"])
                String(memory.array(), 0, part.length)
            }
        }
        assertEquals("hello", read("5000000000000-5000000000004/$size", length = "5"))
        // 2^64 more than the right numbers
        assertFailsWith<IOException> { read("18446749073709551616-18446749073709551620/18446749073709551621", "5") }
        assertFailsWith<IOException> { read("5000000000000-5000000000004/$size", length = "18446744073709551621") }
    }

    /**
     * [Section 8.6](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.6):
     *
     * > A user agent SHOULD NOT send a Content-Length header field when the request message does not contain content
     * > and the method semantics do not anticipate such data.
     *
     * A new file is empty, and there the length has to say so.
     */
    @Test
    fun `8_6 only requests that can have content say its length`() = FakeServer.agreeing().use {
        val client = WebDavClient(it.url)
        client.read("/a", null, 0, ByteBuffer.allocate(5))
        client.canChangeParts()
        client.create("/a")
        client.move("/a", "/b", isFolder = false)
        client.delete("/b")
        assertEquals(
            listOf("GET" to null, "OPTIONS" to null, "PUT" to "0", "MOVE" to null, "DELETE" to null),
            it.requests.map { request -> request.method to request["Content-Length"] },
        )
    }

    /**
     * [Section 10.1.5](https://www.rfc-editor.org/rfc/rfc9110.html#section-10.1.5):
     *
     * > A user agent SHOULD send a User-Agent header field in each request unless specifically configured not to do so.
     * > ... A sender SHOULD limit generated product identifiers to what is necessary to identify the product
     *
     * Whoever looks at the log of a server wants to see where a request comes from, and Java's own name would not help.
     */
    @Test
    fun `10_1_5 every request says that it is from kdav-fuse`() = FakeServer.agreeing().use {
        val client = WebDavClient(it.url)
        client.find("/")
        client.createFolder("/a")
        for (request in it.requests) {
            assertEquals("kdav-fuse", request["User-Agent"])
            // Only for requests that a person has caused, which nobody can know here.
            assertNull(request["From"])
        }
    }
}
