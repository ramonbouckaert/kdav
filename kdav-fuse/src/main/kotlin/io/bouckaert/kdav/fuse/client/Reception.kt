package io.bouckaert.kdav.fuse.client

import io.bouckaert.kdav.compression.Coding
import io.bouckaert.kdav.compression.CorruptContentException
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
 * Puts the part of a file that starts at [offset] directly into [memory], and answers how many bytes there were. If a
 * [coding] was asked for, the part can come compressed with that.
 *
 * The memory belongs to somebody else. When this is closed, it is not written to anymore, although parts of a response
 * can still arrive then: from a request that took too long, or that was made again.
 */
internal class Reception(
    private val offset: Long,
    private val memory: ByteBuffer,
    private val coding: Coding? = null,
) : BodyHandler<Int>, AutoCloseable {
    /** The one response that may be written. */
    private var current: Writer? = null
    private var isClosed = false

    @Synchronized
    override fun apply(response: ResponseInfo): BodySubscriber<Int> {
        forget()
        val header = response.headers().firstValue("Content-Range").orElse("")
        return when (response.statusCode()) {
            PARTIAL_CONTENT -> {
                val range = ContentRange.parse(header, coding)
                when {
                    isClosed -> refusing(ProtocolException("Nobody waits for this anymore"))
                    // Whatever has compressed this has done so to all of the file, and the numbers are from that.
                    response.headers().codings.isNotEmpty() ->
                        failing("The server has compressed the file, although nobody has asked for that")
                    // It can end before what was asked for, but it has to start there.
                    range?.first == offset -> Writer(memory.duplicate(), range).also { current = it }
                    else -> failing("The server has sent another part of the file than asked for: $header")
                }
            }
            OK -> when {
                // Nobody can ask for a part of nothing, so this is right for an empty file.
                response.isEmpty -> BodySubscribers.replacing(0)
                coding != null -> refusing(UnitRefusedException())
                else -> failing("The server has sent the whole file instead of a part")
            }
            // Whoever knows the unit says how long the file is in that.
            AFTER_END -> if (coding == null || header.startsWith(coding.rangeUnit, ignoreCase = true)) {
                BodySubscribers.replacing(0)
            } else {
                refusing(UnitRefusedException())
            }
            else -> BodySubscribers.replacing(0)
        }
    }

    private val ResponseInfo.isEmpty get() = headers().firstValueAsLong("Content-Length").orElse(-1) == 0L

    @Synchronized
    override fun close() {
        isClosed = true
        forget()
    }

    private fun forget() {
        current?.decoder?.close()
        current = null
    }

    @Synchronized
    private fun forget(writer: Writer) {
        if (writer == current) forget()
    }

    @Synchronized
    private fun write(writer: Writer, items: List<ByteBuffer>) {
        if (writer == current) items.forEach(writer::write)
    }

    /** Answers how many bytes [writer] has written. After that, it cannot write any more. */
    @Synchronized
    private fun finish(writer: Writer): Int {
        if (writer != current) throw ProtocolException("Nobody waits for this anymore")
        return writer.finish().also { forget() }
    }

    private fun failing(message: String): BodySubscriber<Int> =
        BodySubscribers.mapping(BodySubscribers.discarding()) { throw ProtocolException(message) }

    /** Fails with [reason] without waiting for the rest, which can be very long. That costs the connection. */
    private fun refusing(reason: IOException) = object : BodySubscriber<Int> {
        override fun getBody(): CompletableFuture<Int> = CompletableFuture.failedFuture(reason)
        override fun onSubscribe(subscription: Flow.Subscription) = subscription.cancel()
        override fun onNext(items: List<ByteBuffer>) = Unit
        override fun onError(e: Throwable) = Unit
        override fun onComplete() = Unit
    }

    /** Writes to what is [free], and makes sure that as much arrives as the server has announced with the [range]. */
    private inner class Writer(private val free: ByteBuffer, private val range: ContentRange) : BodySubscriber<Int> {
        val decoder = range.coding?.decoder()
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

        fun write(item: ByteBuffer) {
            if (decoder == null) {
                if (item.remaining() > free.remaining()) throw tooMuch()
                free.put(item)
                return
            }
            // When it is full, there can still be an end that belongs to what is there.
            val more = ByteBuffer.allocate(1)
            try {
                decoder.decode(item, free)
                if (!free.hasRemaining()) decoder.decode(item, more)
            } catch (e: CorruptContentException) {
                throw ProtocolException(e.message) // the same request would get the same answer
            }
            if (more.position() > 0) throw tooMuch()
        }

        private fun tooMuch() = ProtocolException("The server has sent too much")

        override fun onError(e: Throwable) {
            forget(this)
            length.completeExceptionally(e)
        }

        override fun onComplete() {
            try {
                length.complete(finish(this))
            } catch (e: IOException) {
                onError(e)
            }
        }

        fun finish(): Int {
            val count = free.position() - start
            if (count.toLong() != range.length) {
                throw ProtocolException("The server has sent $count bytes instead of ${range.length}")
            }
            if (decoder?.isComplete == false) throw ProtocolException("The server has not sent the end")
            return count
        }
    }

    private companion object {
        const val OK = 200
        const val PARTIAL_CONTENT = 206
        const val AFTER_END = 416
    }
}
