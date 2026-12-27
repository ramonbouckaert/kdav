package io.bouckaert.kdav.server

import java.net.InetSocketAddress
import java.net.StandardSocketOptions
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import kotlin.io.path.exists
import kotlin.io.path.writeBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Requests that a client sends before it has read the answers to the ones before. */
class Http1RequestsTest {
    /** Sends as much of this as the server takes, and returns how much that is. */
    private fun SocketChannel.writeAll(content: ByteBuffer): Int {
        configureBlocking(false)
        var lastWritten = System.nanoTime()
        while (content.hasRemaining() && System.nanoTime() - lastWritten < 1_000_000_000) {
            if (write(content) > 0) lastWritten = System.nanoTime() else Thread.sleep(10)
        }
        return content.position()
    }

    /** Has the server wait for a client that does not read a large answer, and sends it an upload meanwhile. */
    private fun ServerTestScope.uploadWhileBusy(test: (sent: Int) -> Unit) {
        directory.resolve("big").writeBytes(ByteArray(SIZE))
        SocketChannel.open().use { channel ->
            channel.setOption(StandardSocketOptions.SO_RCVBUF, 16 * 1024)
            channel.connect(InetSocketAddress("127.0.0.1", port))
            val head = "GET /big HTTP/1.1\r\nHost: localhost\r\n\r\n" +
                "PUT /a HTTP/1.1\r\nHost: localhost\r\nContent-Length: $SIZE\r\n\r\n"
            test(channel.writeAll(ByteBuffer.wrap(head.toByteArray() + ByteArray(SIZE))))
        }
    }

    /** Otherwise anybody could fill the memory of the server. */
    @Test
    fun `not much is read of a request that has to wait`() = serverTest {
        uploadWhileBusy { sent -> assertTrue(sent < SIZE / 2, "The server has taken $sent bytes") }
    }

    @Test
    fun `a request that has to wait is not done if the client goes away`() = serverTest {
        uploadWhileBusy { }
        connect {
            request("OPTIONS /")
            assertEquals(200, response().status)
        }
        Thread.sleep(500)
        assertFalse(directory.resolve("a").exists())
    }

    private companion object {
        /** Much more than the server and Linux keep for a client that does not read. */
        const val SIZE = 64 * 1024 * 1024
    }
}
