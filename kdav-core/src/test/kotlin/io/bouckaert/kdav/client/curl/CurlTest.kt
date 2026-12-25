package io.bouckaert.kdav.client.curl

import io.bouckaert.kdav.client.ClientTestScope
import io.bouckaert.kdav.client.clientTest
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

/** curl and Wget, which scripts use. Recorded from curl 8.18.0 and Wget 1.25.0 in December 2026. */
class CurlTest {
    private fun session(test: ClientTestScope.() -> Unit) =
        clientTest("User-Agent: curl/8.18.0", "Accept: */*", test = test)

    @Test
    fun `upload a large file`() = session {
        val content = "0123456789abcdef".repeat(131_072)
        expect(201, "PUT /big", "Expect: 100-continue", body = content)
        assertEquals(content, directory.resolve("big").readText())
    }

    @Test
    fun `upload from a pipe`() = session {
        expect(201, "PUT /pipe", "Transfer-Encoding: chunked", "Expect: 100-continue", body = "hello, pipe\n")
        assertEquals("hello, pipe\n", directory.resolve("pipe").readText())
    }

    @Test
    fun `upload to a folder that does not exist`() = session {
        expect(409, "PUT /none/x", "Expect: 100-continue", body = "0123456789abcdef".repeat(131_072))
        expect(409, "PUT /none/x", body = "hello")
        assertEquals(emptyList(), directory.listDirectoryEntries())
    }

    @Test
    fun `continue a download`() = session {
        directory.resolve("a").writeText("0123456789")
        for (headers in listOf(emptyArray(), arrayOf("Accept-Encoding: identity", "Connection: Keep-Alive"))) {
            val rest = expect(206, "GET /a", "Range: bytes=4-", *headers)
            assertEquals(listOf("456789", "bytes 4-9/10"), listOf(rest.text, rest["Content-Range"]))
        }
        expect(416, "GET /a", "Range: bytes=10-") // it was complete already
    }

    @Test
    fun `download only what is new`() = session {
        directory.resolve("a").writeText("0123456789")
        val modified = expect(200, "GET /a")["Last-Modified"]
        expect(304, "GET /a", "If-Modified-Since: $modified")
        expect(200, "GET /a", "If-Modified-Since: Mon, 01 Jan 2024 00:00:00 GMT")
    }
}
