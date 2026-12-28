package io.bouckaert.kdav.fuse.file

import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

/**
 * What the server says to a question that this sends with [ask] before anybody wants to know it. This is not a cache,
 * so the answer can be used for only a second.
 */
internal class EarlyAnswer<T>(private val now: () -> Long, ask: () -> CompletableFuture<T>) {
    /** When the server was asked. */
    val time = now()
    private val answer = ask()

    /** An answer that is still to come is as new as that to any other question. */
    val isCurrent: Boolean get() = !answer.isDone || now() - time < CURRENT

    /** Waits for the answer. Fails with an [ExecutionException] if there is none. */
    fun await(): T = answer.get()

    /** Waits for the answer. Null if there is none, for whatever reason: who asks once more will see that. */
    fun awaitOrNull(): T? = try {
        await()
    } catch (_: ExecutionException) {
        null
    }

    private companion object {
        val CURRENT = Duration.ofSeconds(1).toNanos()
    }
}
