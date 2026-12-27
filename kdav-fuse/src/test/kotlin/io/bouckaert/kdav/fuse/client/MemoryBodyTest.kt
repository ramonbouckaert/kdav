package io.bouckaert.kdav.fuse.client

import java.nio.ByteBuffer
import java.util.concurrent.Flow
import kotlin.test.Test
import kotlin.test.assertEquals

class MemoryBodyTest {
    private val received = mutableListOf<String>()

    private fun send(requests: Flow.Subscription.() -> Unit) {
        val body = MemoryBody(ByteBuffer.wrap("hello".toByteArray()).position(1))
        assertEquals(4, body.contentLength())
        body.subscribe(object : Flow.Subscriber<ByteBuffer> {
            override fun onSubscribe(subscription: Flow.Subscription) = subscription.requests()
            override fun onNext(item: ByteBuffer) = received.plusAssign(Charsets.UTF_8.decode(item).toString())
            override fun onError(e: Throwable) = throw e
            override fun onComplete() = received.plusAssign("done")
        })
    }

    @Test
    fun `everything is sent once`() {
        // The same body can also be sent a second time, if the connection is lost.
        repeat(2) {
            received.clear()
            send {
                request(1)
                request(1)
            }
            assertEquals(listOf("ello", "done"), received)
        }
    }

    @Test
    fun `nothing is sent after it was cancelled`() {
        send {
            cancel()
            request(1)
        }
        assertEquals(emptyList(), received)
    }
}
