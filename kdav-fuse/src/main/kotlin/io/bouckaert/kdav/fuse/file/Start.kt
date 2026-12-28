package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Opening
import io.bouckaert.kdav.fuse.client.WebDavClient
import java.nio.ByteBuffer
import java.time.Duration
import java.util.concurrent.CompletableFuture

/**
 * The attributes of the file at [path] and its first bytes, which are asked for when this is made. The file should have
 * this [size]. For a small file, that is all of it, so opening and reading it takes one round trip instead of two.
 */
internal class Start(client: WebDavClient, val path: String, size: Long, private val now: () -> Long) {
    private val time = now()

    @Volatile
    private var answer = client.startOpening(path, ByteBuffer.allocate(minOf(size, SIZE).toInt()))

    /** An answer that is still to come is as new as that to any other question. */
    val isCurrent: Boolean get() = !answer.isDone || now() - time < CURRENT

    /** Waits for the answer. Null if there is none, for whatever reason: who asks once more will see that. */
    fun await(): Opening? = answer.get()

    /** Gives the memory back. After this, there is no answer. */
    fun forget() {
        answer = CompletableFuture.completedFuture(null)
    }

    companion object {
        /** In bytes. The kernel mostly reads this much at first. */
        const val SIZE = 128L shl 10

        /** For how long this can be used, in nanoseconds. */
        private val CURRENT = Duration.ofSeconds(1).toNanos()
    }
}
