package io.bouckaert.kdav.fuse.client

import java.io.IOException
import java.io.InputStream
import java.net.http.HttpResponse.BodySubscriber
import java.net.http.HttpTimeoutException
import java.nio.ByteBuffer
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Flow
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Reads the body of a response while it arrives. That can take any time, but this gives up if nothing arrives for as
 * long as its [patience], and Java's own class for that would wait forever.
 */
internal class AnswerStream(private val patience: Duration) : InputStream(), BodySubscriber<InputStream> {
    /** Something that has arrived: some bytes, or that there are no more, or that the rest has been lost. */
    private class Arrival(val buffers: List<ByteBuffer>, val isEnd: Boolean = false, val failure: Throwable? = null)

    // Never more than two, because the next bytes are only asked for when these are taken.
    private val arrivals = LinkedBlockingQueue<Arrival>()
    private lateinit var subscription: Flow.Subscription
    private var current = Arrival(emptyList())
    private var index = 0
        private var isClosed = false

    override fun getBody(): CompletableFuture<InputStream> = CompletableFuture.completedFuture(this)

    /** Java gives away the body before it calls this, so that can already be closed. */
    @Synchronized
    override fun onSubscribe(subscription: Flow.Subscription) {
        this.subscription = subscription
        if (isClosed) subscription.cancel() else subscription.request(1)
    }

    override fun onNext(buffers: List<ByteBuffer>) {
        arrivals.add(Arrival(buffers))
    }

    override fun onError(e: Throwable) {
        arrivals.add(Arrival(emptyList(), failure = e))
    }

    override fun onComplete() {
        arrivals.add(Arrival(emptyList(), isEnd = true))
    }

    override fun read(): Int {
        val byte = ByteArray(1)
        return if (read(byte, 0, 1) < 0) -1 else byte[0].toInt() and 0xff
    }

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        val buffer = next() ?: return -1
        val count = minOf(length, buffer.remaining())
        buffer.get(bytes, offset, count)
        return count
    }

    /** Waits for something to read. Null at the end. */
    private fun next(): ByteBuffer? {
        while (true) {
            while (index < current.buffers.size) {
                current.buffers[index].takeIf { it.hasRemaining() }?.let { return it }
                index++
            }
            current.failure?.let { throw IOException("The answer of the server has been cut off", it) }
            if (current.isEnd) return null
            current = arrivals.poll(patience.toMillis(), TimeUnit.MILLISECONDS)
                ?: Arrival(emptyList(), failure = HttpTimeoutException("The server has stopped sending"))
            index = 0
            if (current.buffers.isNotEmpty()) subscription.request(1)
        }
    }

    /** Does not wait for the rest. The connection cannot be used again if there is any. */
    @Synchronized
    override fun close() {
        isClosed = true
        if (!current.isEnd && ::subscription.isInitialized) subscription.cancel()
    }
}
