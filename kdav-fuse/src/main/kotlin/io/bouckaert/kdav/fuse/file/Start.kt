package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Opening
import io.bouckaert.kdav.fuse.client.WebDavClient
import java.nio.ByteBuffer

/**
 * The attributes of the file at [path] and its first bytes, which are asked for when this is made. The file should have
 * this [size]. For a small file, that is all of it, so opening and reading it takes one round trip instead of two.
 */
internal class Start(client: WebDavClient, val path: String, size: Long, now: () -> Long) {
    @Volatile
    private var answer: EarlyAnswer<Opening?>? =
        EarlyAnswer(now) { client.startOpening(path, ByteBuffer.allocate(minOf(size, SIZE).toInt())) }

    val isCurrent: Boolean get() = answer?.isCurrent == true

    /** Like [EarlyAnswer.awaitOrNull]. */
    fun await(): Opening? = answer?.awaitOrNull()

    /** Gives the memory back. After this, there is no answer. */
    fun forget() {
        answer = null
    }

    companion object {
        /** In bytes. The kernel mostly reads this much at first. */
        const val SIZE = 128L shl 10
    }
}
