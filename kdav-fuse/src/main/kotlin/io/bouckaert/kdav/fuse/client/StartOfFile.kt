package io.bouckaert.kdav.fuse.client

import io.bouckaert.kdav.compression.Coding
import io.bouckaert.kdav.compression.Encoder
import io.bouckaert.kdav.compression.Step
import java.net.http.HttpRequest.BodyPublisher
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Flow

/**
 * Sends the first [size] bytes of a file as the body of a request, and gets them with [read] while it does. That must
 * not wait, because the thread that sends this is also the one that receives what is read. If there is a [coding], this
 * compresses them with it.
 */
internal class StartOfFile(
    private val size: Long,
    private val coding: Coding? = null,
    private val read: (offset: Long, memory: ByteBuffer) -> CompletableFuture<*>,
) : BodyPublisher {
    /** A negative number says that nobody knows. */
    override fun contentLength() = if (coding == null) size else -1

    override fun subscribe(subscriber: Flow.Subscriber<in ByteBuffer>) = subscriber.onSubscribe(Sending(subscriber))

    private inner class Sending(private val subscriber: Flow.Subscriber<in ByteBuffer>) : Flow.Subscription {
        private val encoder: Encoder? = coding?.encoder(size)
        private var offset = 0L
        private var wanted = 0L
        private var isReading = false
        private var isDone = false

        @Synchronized
        override fun request(count: Long) {
            wanted += count
            readNext()
        }

        private fun readNext() {
            if (isDone || isReading || wanted == 0L) return
            isReading = true
            wanted--
            val memory = ByteBuffer.allocate(minOf(size - offset, PART).toInt())
            read(offset, memory).whenComplete { _, failure -> send(memory, failure) }
        }

        @Synchronized
        private fun send(memory: ByteBuffer, failure: Throwable?) {
            if (isDone) return
            isReading = false
            if (failure != null) {
                cancel()
                return subscriber.onError(failure)
            }
            offset += memory.remaining()
            val content = encoded(memory)
            if (offset == size) cancel() // before the subscriber gets this and asks for more
            subscriber.onNext(content)
            if (isDone) subscriber.onComplete()
            readNext()
        }

        private fun encoded(memory: ByteBuffer): ByteBuffer {
            if (encoder == null) return memory
            // Without the flush, there could be nothing to send yet. In HTTP/1.1, an empty chunk would be the last one.
            val step = if (offset == size) Step.Finish else Step.Flush
            var result = ByteBuffer.allocate(memory.remaining() / 2 + SMALLEST)
            while (!encoder.encode(memory, result, step)) {
                result = ByteBuffer.allocate(2 * result.capacity()).put(result.flip())
            }
            return result.flip()
        }

        @Synchronized
        override fun cancel() {
            isDone = true
            encoder?.close()
        }
    }

    private companion object {
        /** In bytes. */
        const val PART = 1L shl 20
        const val SMALLEST = 1024
    }
}
