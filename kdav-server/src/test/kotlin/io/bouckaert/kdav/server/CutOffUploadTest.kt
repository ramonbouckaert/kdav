package io.bouckaert.kdav.server

import java.net.Socket
import java.net.URI
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Uploads over HTTP/1.1 that end too early (RFC 9112 section 8). The server is a process of its own, because Ktor notices
 * more of this if Java checks assertions, as it does in the process of the tests.
 */
class CutOffUploadTest {
    private val server = LinuxServer(LinuxServer.user("alice", "secret", "root"))
    private val directory = server.directory
    private val port = URI(server.url).port
    private val start = "PUT /a HTTP/1.1\r\nHost: localhost\r\nAuthorization: Basic " +
        Base64.getEncoder().encodeToString("alice:secret".toByteArray())

    @AfterTest
    fun tearDown() = server.close()

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Nothing happens" }
            Thread.sleep(20)
        }
    }

    private fun isUploading() = directory.listDirectoryEntries(".kdav-upload-*").isNotEmpty()

    private fun Socket.send(text: String) = getOutputStream().write(text.toByteArray())

    /** Starts to replace a file, and checks that it stays as it was if the upload ends like this. */
    private fun assertNotReplaced(header: String, body: String, end: Socket.() -> Unit) {
        val file = directory.resolve("a")
        file.writeText("old")
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 10_000
            socket.send("$start\r\n$header\r\n\r\n")
            await { isUploading() }
            socket.send(body)
            socket.end()
            await { !isUploading() }
        }
        assertEquals("old", file.readText())
    }

    @Test
    fun `nothing is stored if the client closes the connection`() {
        assertNotReplaced("Transfer-Encoding: chunked", "5\r\nhel") { close() }
        assertNotReplaced("Transfer-Encoding: chunked", "5\r\nhello\r\n") { close() }
        assertNotReplaced("Content-Length: 5", "hel") { close() }
    }

    @Test
    fun `nothing is stored if the connection is reset`() =
        assertNotReplaced("Transfer-Encoding: chunked", "5\r\nhello\r\n") {
            setSoLinger(true, 0)
            close()
        }

    @Test
    fun `nothing is stored if a chunk is invalid`() =
        assertNotReplaced("Transfer-Encoding: chunked", "5\r\nhello\r\nx\r\n") {
            // There may also be an answer before the connection is closed.
            val answer = getInputStream().readBytes().decodeToString()
            assertTrue(answer.isEmpty() || answer.startsWith("HTTP/1.1 400 "), answer)
        }

    @Test
    fun `an upload that is complete is stored even if the client does not wait`() {
        Socket("127.0.0.1", port).use {
            it.send("$start\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n0\r\n\r\n")
        }
        val file = directory.resolve("a")
        await { file.exists() }
        assertEquals("hello", file.readText())
    }
}
