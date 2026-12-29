package io.bouckaert.kdav.fuse.client

import java.net.http.HttpClient
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** All connections to the server, until this computer goes to sleep. After that, there are others. */
internal class Connections(
    val client: HttpClient,
    /** Whether there may be no network yet, because this computer has just woken up. */
    val isEarly: () -> Boolean,
) : AutoCloseable {
    private val end = CountDownLatch(1)
    val isClosed: Boolean get() = end.count == 0L

    /** Waits for some [time] in milliseconds, but only until these are closed. */
    fun waitFor(time: Long) {
        end.await(time, TimeUnit.MILLISECONDS)
    }

    /** Whoever waits for an answer gets an error at once. */
    override fun close() {
        end.countDown() // before, so that they know the reason
        client.shutdownNow()
    }
}
