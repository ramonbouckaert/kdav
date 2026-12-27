package io.bouckaert.kdav.server.standards.rfc9110

import io.bouckaert.kdav.server.Http1Client
import io.bouckaert.kdav.server.serverTest
import java.net.URLEncoder
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/** How long URLs can be (RFC 9110 section 4.1). */
class UrlLengthTest {
    /** Folders in each other, with names as long as Linux allows. Each character is three bytes, and nine in a URL. */
    private val names = List(14) { "$it".padStart(3, '0') + "あ".repeat(84) }
    private val url = names.joinToString("") { "/" + URLEncoder.encode(it, Charsets.UTF_8) }

    private fun Http1Client.status(line: String, vararg headers: String, body: String? = null): Int {
        request(line, *headers, body = body)
        return response().status
    }

    /**
     * [Section 4.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-4.1):
     *
     * > It is RECOMMENDED that all senders and recipients support, at a minimum, URIs with lengths of 8000 octets in
     * > protocol elements.
     *
     * A path on Linux can have 4096 bytes, which are up to 12288 in a URL. Folders with Japanese names get there soon.
     * Such a URL can be in the request line and in several headers at once.
     */
    @Test
    fun `4_1 URLs can be as long as paths on Linux`() = serverTest {
        Files.createDirectories(directory.resolve(names.joinToString("/")))
        check(url.length > 10_000)
        connect {
            assertEquals(201, status("PUT $url/a", body = "x"))
            val headers = arrayOf("Destination: http://localhost$url/b", "If: <$url> (Not <DAV:no-lock>)")
            assertEquals(201, status("MOVE $url/a", *headers))
            request("PROPFIND $url", "Depth: 1")
            assertContains(response().body, "<D:href>$url/b</D:href>")
            request("GET $url/b")
            assertEquals("x", response().body)
        }
    }

    /**
     * [Section 4.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-4.1), as above.
     *
     * With HTTP/2, the server first tells the client what it allows, and the client has to confirm that.
     */
    @Test
    fun `4_1 URLs can be as long over HTTP 2`() = serverTest {
        Files.createDirectories(directory.resolve(names.joinToString("/")))
        connectHttp2 {
            acknowledgeSettings()
            headers(1, "PUT", "$url/a", isLast = true)
            assertEquals(201, response(1).status)
            headers(3, "MOVE", "$url/a", "destination" to "http://localhost$url/b", isLast = true)
            assertEquals(201, response(3).status)
        }
    }

    /**
     * [Section 15.5.15](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.5.15):
     *
     * > The 414 (URI Too Long) status code indicates that the server is refusing to service the request because the
     * > target URI is longer than the server is willing to interpret.
     *
     * Linux has no path that is as long as this. The next length is more than kdav reads at all.
     */
    @Test
    fun `15_5_15 a URL that is too long gets 414`() = serverTest {
        assertEquals(414, connect { status("GET /" + "a".repeat(17_000)) })
        assertEquals(414, connect { status("GET /" + "a".repeat(1_000_000)) })
    }
}
