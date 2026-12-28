package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Place
import io.bouckaert.kdav.fuse.client.StatusException
import io.bouckaert.kdav.fuse.client.WebDavClient
import java.nio.ByteBuffer

/**
 * What a program has got by opening a [file].
 *
 * If it can only read, everything that it reads is from one [version]. Otherwise it could get the start of one and the
 * rest of another. It goes on with a newer one if that only has more at the end, like a log, or if it starts again.
 */
internal class Handle(
    val file: OpenFile,
    /** Null if the program can also write. Then it gets what there is, like the other programs that write. */
    @Volatile var version: String?,
    /** Whether the kernel can still use what it has of the file. */
    val keepsCache: Boolean,
    /** Whether the kernel may not keep anything of the file, nor use what it has. */
    val isDirect: Boolean,
    private val client: WebDavClient,
    private val kernel: KernelView,
    blocks: Blocks,
    start: Start? = null,
) {
    private val ahead = ReadAhead(client, blocks, start)

    /** The last few bytes that were read, and where they start. */
    private val last = ByteBuffer.allocate(if (version == null) 0 else SAMPLE).limit(0)
    private var lastStart = 0L
    private var hasRead = false
    private var hasReachedEnd = false

    /** Fills [memory] and returns how many bytes there were. There are only fewer at the end of the file. */
    fun read(memory: ByteBuffer, offset: Long): Int {
        file.settle()
        repeat(TRIES) {
            val wanted = version ?: return readAny(memory, offset)
            try {
                val count = ahead.read(file.path, wanted, offset, memory.slice())
                remember(memory.slice(0, count), offset, isEnd = count < memory.remaining())
                return count
            } catch (e: StatusException) {
                if (e.status != CHANGED) throw e
                follow(wanted, offset)
            }
        }
        throw FileException(Failure.Stale)
    }

    private fun readAny(memory: ByteBuffer, offset: Long): Int {
        val before = file.etag
        val part = client.read(file.path, null, offset, memory)
        if (part.length > 0) file.found(part.etag, before)
        return part.length
    }

    @Synchronized
    private fun remember(content: ByteBuffer, offset: Long, isEnd: Boolean) {
        hasRead = true
        hasReachedEnd = isEnd
        val count = minOf(content.remaining(), SAMPLE)
        if (count == 0) return
        lastStart = offset + content.remaining() - count
        last.clear().put(content.slice(content.remaining() - count, count)).flip()
    }

    /** Goes on with the version that there is now instead of [old], if a read at [offset] of that fits the others. */
    @Synchronized
    private fun follow(old: String, offset: Long) {
        if (version != old) return
        val now = client.find(file.path)
        val etag = now.etag
        // The kernel would cut off the file where it thinks that it ends.
        val isNewStart = offset == 0L && (!hasRead || hasReachedEnd) && kernel.hasSize(file.path, now.size)
        if (etag == null || !isNewStart && !continues(etag)) throw FileException(Failure.Stale)
        ahead.clear()
        version = etag
    }

    /** Whether the version [etag] still has what was read last. */
    private fun continues(etag: String): Boolean {
        if (!last.hasRemaining()) return false
        val memory = ByteBuffer.allocate(last.remaining())
        return client.read(file.path, etag, lastStart, memory).length == last.remaining() && memory == last
    }

    fun write(content: ByteBuffer, place: Place) = file.write(content, place)

    /** We have changed the file from the version [from] to [next]. */
    fun changed(next: String?, from: String?) {
        ahead.clear()
        if (version != null && version == from) version = next
    }

    fun close() = ahead.clear()

    private companion object {
        /** In bytes. */
        const val SAMPLE = 4096
        const val TRIES = 3
        const val CHANGED = 412
    }
}
