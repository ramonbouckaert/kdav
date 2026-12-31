package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Place
import io.bouckaert.kdav.fuse.client.Status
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
    @Volatile var isDirect: Boolean,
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
        val path = file.path
        val wanted = version
        return try {
            read(path, wanted, memory, offset)
        } catch (e: StatusException) {
            if (e.status != Status.NOT_FOUND && (e.status != Status.CONDITION_FAILED || wanted == null)) throw e
            // We may just be moving or changing the file. This waits until that is done, and then nobody here can do it
            // again until the program has got something.
            synchronized(file) {
                file.settle()
                if (e.status == Status.NOT_FOUND && file.path == path) throw e
                readAgain(memory, offset, old = wanted.takeIf { e.status == Status.CONDITION_FAILED })
            }
        }
    }

    private fun read(path: String, wanted: String?, memory: ByteBuffer, offset: Long): Int {
        if (wanted == null) return readAny(path, memory, offset)
        val count = ahead.read(path, wanted, offset, memory.slice())
        if (!isDirect) kernel.hasRead(path, wanted, count)
        remember(memory.slice(0, count), offset, isEnd = count < memory.remaining())
        return count
    }

    /** Reads from the version that there is now, which is not the [old] one anymore. */
    private fun readAgain(memory: ByteBuffer, offset: Long, old: String?): Int {
        var refused = old
        repeat(TRIES) {
            refused?.let { goOn(it, memory, offset) }?.let { return it }
            val wanted = version
            try {
                return read(file.path, wanted, memory, offset)
            } catch (e: StatusException) {
                if (e.status != Status.CONDITION_FAILED || wanted == null) throw e
                refused = wanted
            }
        }
        throw FileException(Failure.Stale)
    }

    /** Whether a read at [offset] needs nothing from the version that was read before. */
    @Synchronized
    private fun isStart(offset: Long) = offset == 0L && (!hasRead || hasReachedEnd)

    private fun readAny(path: String, memory: ByteBuffer, offset: Long): Int {
        val before = file.etag
        val part = client.read(path, null, offset, memory)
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

    /**
     * Goes on with the version that there is now instead of [old], if that fits what was read before. Returns how many
     * bytes at [offset] are in [memory], or null if they still have to be read.
     */
    @Synchronized
    private fun goOn(old: String, memory: ByteBuffer, offset: Long): Int? = when {
        version != old -> null
        !isStart(offset) -> follow(memory, offset)
        isDirect -> startAgain(memory, offset)
        canStartAgain() -> null
        else -> follow(memory, offset)
    }

    private fun startAgain(memory: ByteBuffer, offset: Long): Int {
        val part = client.read(file.path, null, offset, memory.slice())
        change(part.etag)
        remember(memory.slice(0, part.length), offset, isEnd = part.length < memory.remaining())
        return part.length
    }

    /** The kernel would cut off the file where it thinks that it ends. */
    private fun canStartAgain(): Boolean {
        val now = client.find(file.path)
        return kernel.hasSize(file.path, now.size).also { if (it) change(now.etag) }
    }

    /**
     * Goes on if the file still has what was read last. This gets that together with what comes next, because a file
     * that others go on to change could be different again when the next request arrives.
     */
    private fun follow(memory: ByteBuffer, offset: Long): Int? {
        val known = last.remaining()
        if (known == 0) throw FileException(Failure.Stale)
        val isNext = offset == lastStart + known
        val found = ByteBuffer.allocate(if (isNext) known + memory.remaining() else known)
        val part = client.read(file.path, null, lastStart, found)
        if (part.length < known || found.slice(0, known) != last) throw FileException(Failure.Stale)
        change(part.etag)
        if (!isNext) return null
        val next = found.slice(known, part.length - known)
        memory.slice().put(next.duplicate())
        remember(next, offset, isEnd = next.remaining() < memory.remaining())
        return next.remaining()
    }

    private fun change(next: String?) {
        ahead.clear()
        version = next ?: throw FileException(Failure.Stale)
    }

    fun write(content: ByteBuffer, place: Place) = file.write(content, place)

    /** We have changed the file from the version [from] to [next]. */
    fun changed(next: String?, from: String?) {
        ahead.clear()
        if (version != null && version == from) version = next
    }

    /** Forgets what was read ahead if the program does not go on to read. */
    fun forgetOld() = ahead.forgetOld()

    fun close() = ahead.clear()

    private companion object {
        /** In bytes. */
        const val SAMPLE = 4096
        const val TRIES = 3
    }
}
