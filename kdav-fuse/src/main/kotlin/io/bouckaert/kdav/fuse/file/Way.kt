package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes
import io.bouckaert.kdav.fuse.client.Quota
import io.bouckaert.kdav.fuse.client.isIn
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * What the server says about the folders on the way to the one at [path], before the list of that. It also says how
 * much room there is. Like a [Listing], this is taken to be right for only two seconds after it has arrived.
 */
internal class Way(
    private val path: String,
    /** What [KernelView.change] was before the server was asked. */
    val change: Long,
    private val now: () -> Long,
) {
    /** When the server was asked. */
    val time = now()
    private val lock = ReentrantLock()
    private val news = lock.newCondition()
    private val folders = HashMap<String, Attributes>()

    /** When everything was there. */
    private var end: Long? = null
    private val answer = CompletableFuture<Quota?>()

    /** Fails if the server has not said anything about the first folder. */
    val quota = EarlyAnswer(now) { answer }

    /** Whether there is no need to ask again yet. */
    val isNew: Boolean get() = isYounger(NEW)

    /** Whether this is still taken to be right. */
    val isCurrent: Boolean get() = isYounger(CURRENT)

    private fun isYounger(age: Long) = lock.withLock { end.let { it == null || now() - it < age } }

    /** Whether the folder at [path] is on this way. The last one is not, because its list has that. */
    fun has(path: String): Boolean = path != this.path && this.path.isIn(path)

    fun add(path: String, attributes: Attributes, quota: Quota?) = lock.withLock {
        folders[path] = attributes
        if (path == "/") answer.complete(quota)
        news.signalAll()
    }

    /** Nothing more comes. */
    fun end() = lock.withLock {
        if (end == null) end = now()
        answer.completeExceptionally(NoSuchElementException("The server does not say how much room there is"))
        news.signalAll()
    }

    /** Waits until [find] has an answer, or cannot get one anymore. */
    fun await(path: String) = lock.withLock {
        while (end == null && path !in folders) news.await()
    }

    /** The folder at [path], or null if this does not say anything about it, or not anymore. */
    fun find(path: String): Found? = lock.withLock {
        folders[path]?.takeIf { isCurrent }?.let { Found(it, time) }
    }

    private companion object {
        val NEW = Duration.ofSeconds(1).toNanos()
        val CURRENT = Duration.ofSeconds(2).toNanos()
    }
}
