package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Quota
import io.bouckaert.kdav.fuse.client.WebDavClient
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

/**
 * Knows how much room there is. The kernel never remembers that, and some programs want to know it for every folder
 * that they open, several times. Before that, the kernel asks for the first folder. So this asks for both at the same
 * time, for as long as programs need it.
 */
internal class QuotaAhead(
    private val client: WebDavClient,
    private val kernel: KernelView,
    private val now: () -> Long = System::nanoTime,
) {
    private inner class Question {
        private val time = now()
        private val change = kernel.change
        private val answer: CompletableFuture<Quota?> = client.startQuota()
        var isUsed = false

        /** An answer that is still to come is as new as that to any other question. */
        val isCurrent get() = kernel.change == change && (!answer.isDone || now() - time < CURRENT)

        fun await(): Quota? = try {
            answer.get()
        } catch (_: ExecutionException) {
            client.quota()
        }
    }

    private var question: Question? = null

    /** When the kernel asked for the first folder. */
    private var asked: Long? = null

    /** Whether a program wanted to know this soon after that, the last time. */
    private var isNeeded = false

    /** The kernel asks for the first folder. */
    @Synchronized
    fun askAhead() {
        asked = now()
        val last = question
        if (last?.isCurrent == true) return
        if (last?.isUsed == false) isNeeded = false
        question = if (isNeeded) Question() else null
    }

    /** Null if the server does not say. */
    fun find(): Quota? {
        val question = synchronized(this) {
            isNeeded = asked?.let { now() - it < CURRENT } ?: false
            val current = question?.takeIf { it.isCurrent } ?: Question().also { question = it }
            current.also { it.isUsed = true }
        }
        return question.await()
    }

    private companion object {
        /** For how long an answer can be used. */
        val CURRENT = Duration.ofSeconds(1).toNanos()
    }
}
