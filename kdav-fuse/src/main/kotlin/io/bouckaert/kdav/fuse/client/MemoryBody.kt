package io.bouckaert.kdav.fuse.client

import java.net.http.HttpRequest.BodyPublisher
import java.nio.ByteBuffer
import java.util.concurrent.Flow

/** Sends what is in [content] as the body of a request. Java's own classes for that would copy it first. */
internal class MemoryBody(private val content: ByteBuffer) : BodyPublisher {
    override fun contentLength() = content.remaining().toLong()

    override fun subscribe(subscriber: Flow.Subscriber<in ByteBuffer>) = subscriber.onSubscribe(
        object : Flow.Subscription {
            private var isDone = false

            override fun request(count: Long) {
                if (isDone) return
                isDone = true
                subscriber.onNext(content.duplicate())
                subscriber.onComplete()
            }

            override fun cancel() {
                isDone = true
            }
        },
    )
}
