package io.bouckaert.kdav.fuse.client

import java.io.IOException
import java.net.ProtocolException
import java.net.http.HttpResponse.BodyHandler
import java.net.http.HttpResponse.BodySubscriber
import java.net.http.HttpResponse.BodySubscribers
import java.net.http.HttpResponse.ResponseInfo
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Flow

/**
 * Puts the part of a file that starts at [offset] directly into [memory], and answers how many bytes there were.
 *
 * The memory belongs to somebody else. When this is closed, it is not written to anymore, although parts of a response
 * can still arrive then: from a request that took too long, or that was made again.
 */
internal class Reception(private val offset: Long, private val memory: ByteBuffer) : BodyHandler<Int>, AutoCloseable {
    /** The one response that may be written. */
    private var current: Writer? = null

    @Synchronized
    override fun apply(response: ResponseInfo): BodySubscriber<Int> {
        current = null
        return when (response.statusCode()) {
            PARTIAL_CONTENT -> {
                val header = response.headers().firstValue("Content-Range").orElse("")
                val range = ContentRange.parse(header)
                // It can end before what was asked for, but it has to start there.
                if (range?.first == offset) Writer(memory.duplicate(), range.length).also { current = it }
                else failing("The server has sent another part of the file than asked for: $header")
            }
            // Nobody can ask for a part of nothing, so this is right for an empty file.
            OK -> if (response.isEmpty) BodySubscribers.replacing(0)
            else failing("The server has sent the whole file instead of a part")
            else -> BodySubscribers.replacing(0)
        }
    }

    private val ResponseInfo.isEmpty get() = headers().firstValueAsLong("Content-Length").orElse(-1) == 0L

    @Synchronized
    override fun close() {
        current = null
    }

    @Synchronized
    private fun write(writer: Writer, items: List<ByteBuffer>) {
        if (writer != current) return
        for (item in items) {
            if (item.remaining() > writer.free.remaining()) throw ProtocolException("The server has sent too much")
            writer.free.put(item)
        }
    }

    private fun failing(message: String): BodySubscriber<Int> =
        BodySubscribers.mapping(BodySubscribers.discarding()) { throw ProtocolException(message) }

    /** Writes to what is [free], and makes sure that as much arrives as the server has [announced]. */
    private inner class Writer(val free: ByteBuffer, private val announced: Long) : BodySubscriber<Int> {
        private val start = free.position()
        private val length = CompletableFuture<Int>()
        private lateinit var subscription: Flow.Subscription

        override fun getBody() = length

        override fun onSubscribe(subscription: Flow.Subscription) {
            this.subscription = subscription
            subscription.request(Long.MAX_VALUE)
        }

        override fun onNext(items: List<ByteBuffer>) = try {
            write(this, items)
        } catch (e: IOException) {
            subscription.cancel()
            onError(e)
        }

        override fun onError(e: Throwable) {
            length.completeExceptionally(e)
        }

        override fun onComplete() {
            val count = free.position() - start
            if (count.toLong() == announced) length.complete(count)
            else onError(ProtocolException("The server has sent $count bytes instead of $announced"))
        }
    }

    private companion object {
        const val OK = 200
        const val PARTIAL_CONTENT = 206
    }
}
