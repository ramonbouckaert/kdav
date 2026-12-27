package io.bouckaert.kdav.fuse.client

import java.net.http.HttpRequest.BodyPublisher
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Flow

/**
 * Sends the first [size] bytes of a file as the body of a request, and gets them with [read] while it does. That must
 * not wait, because the thread that sends this is also the one that receives what is read.
 */
internal class StartOfFile(
    private val size: Long,
    private val read: (offset: Long, memory: ByteBuffer) -> CompletableFuture<*>,
) : BodyPublisher {
    override fun contentLength() = size

    override fun subscribe(subscriber: Flow.Subscriber<in ByteBuffer>) = subscriber.onSubscribe(Sending(subscriber))

    private inner class Sending(private val subscriber: Flow.Subscriber<in ByteBuffer>) : Flow.Subscription {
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
            offset += memory.remaining()
            isDone = failure != null || offset == size
            isReading = false
            if (failure == null) subscriber.onNext(memory) else subscriber.onError(failure)
            if (failure == null && isDone) subscriber.onComplete()
            readNext()
        }

        @Synchronized
        override fun cancel() {
            isDone = true
        }
    }

    private companion object {
        const val PART = 1L shl 20
    }
}
