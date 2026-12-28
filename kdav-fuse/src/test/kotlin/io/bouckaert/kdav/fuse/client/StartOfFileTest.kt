package io.bouckaert.kdav.fuse.client

import io.bouckaert.kdav.compression.Coding
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Flow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StartOfFileTest {
    private val events = mutableListOf<String>()
    private val reads = mutableListOf<CompletableFuture<Unit>>()
    private val content = StartOfFile((5L shl 19)) { offset, memory ->
        events += "read ${memory.remaining()} at $offset"
        CompletableFuture<Unit>().also { reads += it }
    }

    private val receiver = object : Flow.Subscriber<ByteBuffer> {
        lateinit var subscription: Flow.Subscription

        override fun onSubscribe(subscription: Flow.Subscription) {
            this.subscription = subscription
        }

        override fun onNext(item: ByteBuffer) {
            events += "got ${item.remaining()}"
        }

        override fun onError(e: Throwable) {
            events += "failed"
        }

        override fun onComplete() {
            events += "done"
        }
    }

    private fun assertHappens(vararg expected: String, action: () -> Unit) {
        events.clear()
        action()
        assertEquals(expected.asList(), events)
    }

    @Test
    fun `nothing is read before there is room for it`() {
        assertEquals(5L shl 19, content.contentLength())
        assertHappens { content.subscribe(receiver) }
        assertHappens("read 1048576 at 0") { receiver.subscription.request(1) }
        assertHappens("got 1048576") { reads.last().complete(Unit) }
        assertHappens("read 1048576 at 1048576") { receiver.subscription.request(5) }
        assertHappens { receiver.subscription.request(5) }
        assertHappens("got 1048576", "read 524288 at 2097152") { reads.last().complete(Unit) }
        assertHappens("got 524288", "done") { reads.last().complete(Unit) }
        assertHappens { receiver.subscription.request(1) }
    }

    @Test
    fun `a failure ends it`() {
        content.subscribe(receiver)
        receiver.subscription.request(5)
        assertHappens("failed") { reads.last().completeExceptionally(IOException()) }
        assertHappens { receiver.subscription.request(1) }
    }

    @Test
    fun `nothing is sent after it was cancelled`() {
        content.subscribe(receiver)
        receiver.subscription.request(5)
        receiver.subscription.cancel()
        assertHappens { reads.last().complete(Unit) }
    }

    /** HTTP/1.1 takes an empty piece for the end, so there must be something in each. */
    @Test
    fun `it can be compressed on the way`() {
        for (coding in Coding.entries) {
            val sent = mutableListOf<ByteBuffer>()
            var subscription: Flow.Subscription? = null
            val body = StartOfFile(3L shl 20, coding) { _, memory ->
                repeat(memory.capacity() / 4) { memory.putInt(it) }
                memory.flip()
                CompletableFuture.completedFuture(Unit)
            }
            assertTrue(body.contentLength() < 0)
            body.subscribe(object : Flow.Subscriber<ByteBuffer> {
                override fun onSubscribe(it: Flow.Subscription) {
                    subscription = it
                }

                override fun onNext(item: ByteBuffer) {
                    sent += item
                }

                override fun onError(e: Throwable) = throw e
                override fun onComplete() = Unit
            })
            subscription!!.request(1)
            assertTrue(sent.single().hasRemaining())
            subscription.request(5)
            assertEquals(3, sent.size)
            val result = ByteBuffer.allocate((3 shl 20) + 1)
            coding.decoder().use {
                for (part in sent) it.decode(part, result)
                assertTrue(it.isComplete)
            }
            assertEquals(3 shl 20, result.position())
            for (index in listOf(0, 1, 262_143, 262_144, 700_000)) {
                assertEquals(index % (1 shl 18), result.getInt(4 * index))
            }
        }
    }
}
