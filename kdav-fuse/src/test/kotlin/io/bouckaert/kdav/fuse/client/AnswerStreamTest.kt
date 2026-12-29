package io.bouckaert.kdav.fuse.client

import io.bouckaert.kdav.fuse.FakeServer
import java.net.ProtocolException
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** More than what fits into the buffers of a connection. */
private const val SIZE = 40 shl 20

class AnswerStreamTest {
    /** The headers can say that already, before Java has said where the rest comes from. */
    @Test
    fun `the connection does not stay open for an answer that cannot be used`() {
        val isLost = CountDownLatch(1)
        FakeServer { _, response ->
            response.write(FakeServer.text("HTTP/1.1 207 Status\nContent-Encoding: br\nContent-Length: $SIZE\n\n"))
            try {
                response.write(ByteArray(SIZE))
            } catch (_: SocketException) {
                isLost.countDown()
            }
            false
        }.use { server ->
            WebDavClient(server.url).use { client ->
                assertFailsWith<ProtocolException> { client.list("/") { _, _ -> } }
                assertTrue(isLost.await(10, TimeUnit.SECONDS))
            }
        }
    }
}
