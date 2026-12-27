package io.bouckaert.kdav.fuse.standards.rfc9112

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.client.Place
import io.bouckaert.kdav.fuse.client.WebDavClient
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * How requests look in HTTP/1.1, and where answers end (RFC 9112). Java does most of this, but it is what decides
 * whether a program gets all of a file, or only a part without knowing.
 */
class MessageTest {
    private val list = "<multistatus xmlns=\"DAV:\">${FakeServer.resource("/a/b")}</multistatus>"

    /** The names in the folder `/a` if the server sends exactly this [answer], and then closes the connection. */
    private fun names(answer: String): List<String> = FakeServer { _, output ->
        output.write(answer.toByteArray())
        false
    }.use { buildList { WebDavClient(it.url).list("/a") { name, _ -> add(name) } } }

    private fun answer(header: String, body: String) = "HTTP/1.1 207 Multi-Status\r\n$header\r\n\r\n$body"

    /** This text in chunks of [size] bytes, each with an [extension] after its length. */
    private fun String.chunked(size: Int, extension: String = ""): String =
        chunked(size) { "%X$extension\r\n$it\r\n".format(it.length) }.joinToString("")

    /**
     * [Section 3.2](https://www.rfc-editor.org/rfc/rfc9112.html#section-3.2) and [section
     * 3.2.1](https://www.rfc-editor.org/rfc/rfc9112.html#section-3.2.1):
     *
     * > If the target URI includes an authority component, then a client MUST send a field value for Host that is
     * > identical to that authority component, excluding any userinfo subcomponent and its "@" delimiter
     *
     * > When making a request directly to an origin server, other than a CONNECT or server-wide OPTIONS request (as
     * > detailed below), a client MUST send only the absolute path and query components of the target URI as the
     * > request-target. If the target URI's path component is empty, the client MUST send "/" as the path within the
     * > origin-form of request-target.
     *
     * The user has given a URL without a path, and later one with a path but no slash at its end.
     */
    @Test
    fun `3_2 the request line has only the path`() = FakeServer.agreeing().use {
        WebDavClient(it.url).find("/")
        WebDavClient(it.url.resolve("/a")).find("/b c")
        assertEquals("PROPFIND / HTTP/1.1", it.requests[0].head.lines().first())
        assertEquals("PROPFIND /a/b%20c HTTP/1.1", it.requests[1].head.lines().first())
        for (request in it.requests) assertEquals(it.url.authority, request["Host"])
    }

    /**
     * [Section 6.3](https://www.rfc-editor.org/rfc/rfc9112.html#section-6.3):
     *
     * > Unless a transfer coding other than chunked has been applied, a client that sends a request containing a
     * > message body SHOULD use a valid Content-Length header field if the message body length is known in advance,
     * > rather than the chunked transfer coding
     *
     * The client always knows it: for what a program writes, for XML, and also for a file that it makes shorter, of
     * which it reads the start while it sends it.
     */
    @Test
    fun `6_3 every body has a length`() = FakeServer.answering {
        if (it.method != "GET") FakeServer.empty(204)
        else "HTTP/1.1 206 Partial Content\nContent-Range: bytes 0-2/5\nETag: \"e\"\nContent-Length: 3\n\nhel"
    }.use {
        val client = WebDavClient(it.url)
        client.write("/a", Place.End, ByteBuffer.allocate(1), null)
        client.setExecutable("/a", true)
        client.shorten("/a", size = 3, etag = "\"e\"")
        for (request in it.requests.filter { request -> request.method != "GET" }) {
            assertEquals("${request.body.length}", request["Content-Length"], "$request")
            assertNull(request["Transfer-Encoding"])
        }
        assertEquals("hel", it.requests.single { request -> request.method == "PUT" }.body)
    }

    /**
     * [Section 6.3](https://www.rfc-editor.org/rfc/rfc9112.html#section-6.3) and [section
     * 8](https://www.rfc-editor.org/rfc/rfc9112.html#section-8):
     *
     * > If the sender closes the connection or the recipient times out before the indicated number of octets are
     * > received, the recipient MUST consider the message to be incomplete and close the connection.
     *
     * > A message body that uses the chunked transfer coding is incomplete if the zero-sized chunk that terminates the
     * > encoding has not been received. ... A response that has neither chunked transfer coding nor Content-Length is
     * > terminated by closure of the connection and, if the header section was received intact, is considered complete
     *
     * In all of these, the XML itself is complete. If something is missing after it, it could have been more files, so
     * it has to be an error. Only without any length is the end of the connection the end of the list.
     */
    @Test
    fun `6_3 and 8 an answer that is cut off is an error`() {
        assertEquals(listOf("b"), names(answer("Content-Length: ${list.length}", list)))
        assertEquals(listOf("b"), names(answer("Transfer-Encoding: chunked", "${list.chunked(50)}0\r\n\r\n")))
        assertEquals(listOf("b"), names(answer("Connection: close", list)))
        for (incomplete in listOf(
            answer("Content-Length: ${list.length + 1}", list), answer("Transfer-Encoding: chunked", list.chunked(50)),
            answer("Transfer-Encoding: chunked", "${list.chunked(50)}5\r\nab"), "HTTP/1.1 207 Multi-Status\r\nContent-",
        )) {
            assertFailsWith<IOException>(incomplete) { names(incomplete) }
        }
    }

    /**
     * [Section 7.1](https://www.rfc-editor.org/rfc/rfc9112.html#section-7.1) and [section
     * 7.1.1](https://www.rfc-editor.org/rfc/rfc9112.html#section-7.1.1):
     *
     * > A recipient MUST be able to parse and decode the chunked transfer coding.
     *
     * > A recipient MUST ignore unrecognized chunk extensions.
     *
     * kdav sends long lists like this, because it does not know their length when it starts. The chunks end in the
     * middle of names here, and there is something after their lengths.
     */
    @Test
    fun `7_1 chunks are put together`() {
        for ((size, extension) in listOf(1 to "", 7 to ";a", 1000 to ";a=b;c=\"d;e\"")) {
            val body = list.chunked(size, extension) + "0$extension\r\n\r\n"
            assertEquals(listOf("b"), names(answer("Transfer-Encoding: chunked", body)), extension)
        }
    }

    /**
     * [Section 7.1.2](https://www.rfc-editor.org/rfc/rfc9112.html#section-7.1.2):
     *
     * > A trailer section allows the sender to include additional fields at the end of a chunked message in order to
     * > supply metadata that might be dynamically generated while the content is sent ... A recipient that removes the
     * > chunked coding from a message MAY selectively retain or discard the received trailer fields.
     *
     * The client has no use for them, but after them it should still have the list.
     */
    @Ignore(
        "Java's HttpClient, which kdav-fuse uses because it has HTTP/3, does not know these in HTTP/1.1, and says " +
            "that the answer is not valid. kdav never sends any. If a proxy did, programs would get an error, and " +
            "nothing that is wrong or not complete. Only another HTTP client, or one of its own, could change this.",
    )
    @Test
    fun `7_1_2 there can be fields after the last chunk`() {
        val body = "${list.chunked(50)}0\r\nExpires: Wed, 21 Oct 2026 07:28:00 GMT\r\n\r\n"
        assertEquals(listOf("b"), names(answer("Transfer-Encoding: chunked", body)))
    }
}
