package io.bouckaert.kdav.server

import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What it costs the server to undo the compression of requests. That it works is tested in `kdav-core`. */
class CompressedBodiesTest {
    /** `hello` in zstd (RFC 8878 section 3.1.1): how it starts, that there are 5 bytes, and then these as they are. */
    private val hello = byteArrayOf(0x28, 0xB5.toByte(), 0x2F, 0xFD.toByte(), 0x20, 5, 0x29, 0, 0) +
        "hello".toByteArray()

    /** Starts to send a file, and returns the status when the server wants the body, or refuses it. */
    private fun Http1Client.start(path: String, coding: String = "zstd"): Int {
        request("PUT $path", "Content-Encoding: $coding", "Content-Length: ${hello.size}", "Expect: 100-continue")
        val response = response()
        if (response.status == 415) assertEquals("gzip", response["Accept-Encoding"])
        return response.status
    }

    private fun Http1Client.finish(): Int {
        socket.getOutputStream().write(hello)
        return response().status
    }

    /**
     * With zstd, a client decides how much memory the server needs, up to 8 MiB, and can then take as long as it likes.
     * So there is a limit for all of them together. The others can use gzip, or nothing, which `kdav-fuse` does by
     * itself. Those that are under way still work, and when they are done or have given up, there is room again.
     */
    @Test
    fun `only so many requests with zstd are read at the same time`() = serverTest {
        val open = mutableListOf<Http1Client>()
        try {
            while (true) {
                val client = Http1Client(port)
                open += client
                if (client.start("/a${open.size}") == 415) break
                assertTrue(open.size < 100, "There must be a limit")
            }
            assertTrue(open.size > 10, "This must not happen in normal use, but there were only ${open.size}")
            connect { assertEquals(100, start("/gzip", "gzip")) }

            assertEquals(201, open.first().finish())
            connect {
                assertEquals(100, start("/b"))
                assertEquals(201, finish())
            }
            assertEquals("hello", directory.resolve("a1").readText())
        } finally {
            open.forEach { it.close() }
        }
        // The server takes a moment to notice that they are gone.
        val answers = generateSequence { connect { start("/c") } }
        assertTrue(100 in answers.take(1000))
    }
}
