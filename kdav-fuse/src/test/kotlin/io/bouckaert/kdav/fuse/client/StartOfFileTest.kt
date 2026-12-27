package io.bouckaert.kdav.fuse.client

import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Flow
import kotlin.test.Test
import kotlin.test.assertEquals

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
}
