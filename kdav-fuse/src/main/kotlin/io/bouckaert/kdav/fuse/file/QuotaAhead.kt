package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Quota
import io.bouckaert.kdav.fuse.client.WebDavClient
import java.time.Duration
import java.util.concurrent.ExecutionException

/**
 * Knows how much room there is. The kernel never remembers that, and some programs want to know it for every folder
 * that they open, several times. Before that, the kernel asks for the first folder. So this asks for both at the same
 * time, for as long as programs need it. If we ask for a [Way], the answer is in there.
 */
internal class QuotaAhead(
    private val client: WebDavClient,
    private val kernel: KernelView,
    private val now: () -> Long = System::nanoTime,
) {
    private inner class Question(
        private val answer: EarlyAnswer<Quota?> = EarlyAnswer(now, client::startQuota),
        private val change: Long = kernel.change,
    ) {
        var isUsed = false
        val isCurrent get() = kernel.change == change && answer.isCurrent

        fun await(): Quota? = try {
            answer.await()
        } catch (_: ExecutionException) {
            client.quota()
        }
    }

    private var question: Question? = null

    /** When the kernel asked for the first folder. */
    private var asked: Long? = null

    /** Whether a program wanted to know this soon after that, the last time. */
    private var isNeeded = false

    /** The kernel asks for the first folder, for which we have asked with this [way] if that is not null. */
    @Synchronized
    fun askAhead(way: Way? = null) {
        asked = now()
        val last = question
        if (last?.isCurrent == true) return
        if (last?.isUsed == false) isNeeded = false
        question = if (way != null) Question(way.quota, way.change) else if (isNeeded) Question() else null
    }

    /** Null if the server does not say. */
    fun find(): Quota? {
        val question = synchronized(this) {
            isNeeded = asked?.let { now() - it < SOON } ?: false
            val current = question?.takeIf { it.isCurrent } ?: Question().also { question = it }
            current.also { it.isUsed = true }
        }
        return question.await()
    }

    private companion object {
        /** How long it can take from the first folder to the question how much room there is. */
        val SOON = Duration.ofSeconds(1).toNanos()
    }
}
