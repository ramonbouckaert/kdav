package io.bouckaert.kdav.client.curl

import io.bouckaert.kdav.client.ClientTestScope
import io.bouckaert.kdav.client.clientTest
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * [curl](https://curl.se/) and [Wget](https://www.gnu.org/software/wget/), which scripts use.
 *
 * Recorded from curl 8.18.0 and Wget 1.25.0 in December 2026. They know nothing of WebDAV, and need only GET, HEAD and
 * PUT with everything that HTTP says about those.
 */
class CurlTest {
    /** A [test] with the headers that curl sends every time. */
    private fun session(test: ClientTestScope.() -> Unit) =
        clientTest("User-Agent: curl/8.18.0", "Accept: */*", test = test)

    /**
     * `curl -T big http://…/big`, with 2 MiB.
     *
     * Before it sends a file of this size, curl asks with `Expect: 100-continue` whether the server wants it. If no
     * answer came, curl would wait for a second and then start anyway, so every upload would be slow.
     */
    @Test
    fun `upload a large file`() = session {
        val content = "0123456789abcdef".repeat(131_072)
        expect(201, "PUT /big", "Expect: 100-continue", body = content)
        assertEquals(content, directory.resolve("big").readText())
    }

    /**
     * `echo … | curl -T - http://…/pipe`.
     *
     * curl does not know how long the input will be. So it sends the body in chunks, without `Content-Length`.
     */
    @Test
    fun `upload from a pipe`() = session {
        expect(201, "PUT /pipe", "Transfer-Encoding: chunked", "Expect: 100-continue", body = "hello, pipe\n")
        assertEquals("hello, pipe\n", directory.resolve("pipe").readText())
    }

    /**
     * RFC 4918 section 9.7.1 wants 409 for this, and not a new folder.
     *
     * For the large file the refusal must come before the body, and curl then does not send it. The small file is sent
     * at once. Its body must be read all the same, since the next request would otherwise begin in the middle of it.
     * Nothing may be left in the folder afterwards.
     */
    @Test
    fun `upload to a folder that does not exist`() = session {
        expect(409, "PUT /none/x", "Expect: 100-continue", body = "0123456789abcdef".repeat(131_072))
        expect(409, "PUT /none/x", body = "hello")
        assertEquals(emptyList(), directory.listDirectoryEntries())
    }

    /**
     * `curl -C -` and `wget -c`, which ask for the rest of a file after the bytes that they have.
     *
     * They differ only in their other headers. The answer must be 206 with the right range. If a server ignored the
     * header and sent 200, the download would have to start again. If the file is complete already, there is no rest,
     * and 416 tells them so.
     */
    @Test
    fun `continue a download`() = session {
        directory.resolve("a").writeText("0123456789")
        for (headers in listOf(emptyArray(), arrayOf("Accept-Encoding: identity", "Connection: Keep-Alive"))) {
            val rest = expect(206, "GET /a", "Range: bytes=4-", *headers)
            assertEquals(listOf("456789", "bytes 4-9/10"), listOf(rest.text, rest["Content-Range"]))
        }
        expect(416, "GET /a", "Range: bytes=10-") // it was complete already
    }

    /**
     * `curl -z` and `wget -N`, which ask for a file only if it has been changed since a date.
     *
     * With the date that the server gave for the file, the answer is 304 without content. With an older date it is the
     * whole file.
     */
    @Test
    fun `download only what is new`() = session {
        directory.resolve("a").writeText("0123456789")
        val modified = expect(200, "GET /a")["Last-Modified"]
        expect(304, "GET /a", "If-Modified-Since: $modified")
        expect(200, "GET /a", "If-Modified-Since: Mon, 01 Jan 2024 00:00:00 GMT")
    }
}
