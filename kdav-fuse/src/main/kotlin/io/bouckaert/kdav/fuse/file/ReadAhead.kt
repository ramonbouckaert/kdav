package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Fetch
import io.bouckaert.kdav.fuse.client.WebDavClient
import java.nio.ByteBuffer

/**
 * Reads a file for one program. If the program reads all of it from the start, or a large part, this asks the server
 * for more than it needs at the moment. Many small requests would take longer, and more of the processor.
 *
 * The kernel sends the reads of one program at the same time, so they do not arrive exactly in order.
 */
internal class ReadAhead(private val client: WebDavClient, private val blocks: Blocks) {
    /** A part of the version [etag] that starts at [start]. */
    private class Block(val etag: String, val start: Long, val memory: ByteBuffer, val fetch: Fetch) {
        /** How many bytes there are, or null if they have not all arrived. */
        var length: Int? = null

        val isWhole get() = length == Blocks.SIZE

        fun has(offset: Long) = offset - start in 0..<Blocks.SIZE
    }

    /** At most two, one after the other. */
    private val ahead = ArrayDeque<Block>()

    /** Where the last read ended, and how many bytes have been read in order until there. */
    private var end = 0L
    private var inOrder = 0L

    /** Fills [memory] from the version [etag], and returns how many bytes there were. */
    fun read(path: String, etag: String, offset: Long, memory: ByteBuffer): Int {
        val block = blockFor(path, etag, offset, memory.remaining())
        val copied = if (block == null) 0 else copy(block, block.fetch.await()?.length, path, offset, memory)
        // At the end of a block, or if there is none. This also makes sure where the end of the file is.
        return if (memory.hasRemaining()) copied + client.read(path, etag, offset + copied, memory).length else copied
    }

    @Synchronized
    private fun blockFor(path: String, etag: String, offset: Long, count: Int): Block? {
        val isInOrder = offset in end - TOLERANCE..end + TOLERANCE
        inOrder = if (isInOrder) inOrder + count else count.toLong()
        end = if (isInOrder) maxOf(end, offset + count) else offset + count
        ahead.find { it.has(offset) && it.etag == etag }?.let { return it }
        if (inOrder < ENOUGH) return null
        clear()
        return start(path, etag, offset)
    }

    private fun start(path: String, etag: String, offset: Long): Block? {
        val memory = blocks.take() ?: return null
        return Block(etag, offset, memory, client.startReading(path, etag, offset, memory.duplicate())).also(ahead::add)
    }

    /** Copies what [block] has to [memory], unless it has gone. */
    @Synchronized
    private fun copy(block: Block, length: Int?, path: String, offset: Long, memory: ByteBuffer): Int {
        if (block !in ahead) return 0
        if (length == null) {
            clear()
            return 0
        }
        block.length = length
        val from = (offset - block.start).toInt()
        val count = minOf(memory.remaining(), length - from).coerceAtLeast(0)
        if (count > 0) memory.put(block.memory.slice(from, count))
        if (block == ahead.last() && block.isWhole && from + count > Blocks.SIZE / 2) {
            // Only now is it certain that nothing will be read from the one before.
            if (ahead.size == 2) drop(ahead.removeFirst())
            start(path, block.etag, block.start + Blocks.SIZE)
        }
        return count
    }

    /** Forgets everything that has been read, because the program reads somewhere else, or the file has changed. */
    @Synchronized
    fun clear() {
        while (ahead.isNotEmpty()) drop(ahead.removeFirst())
    }

    private fun drop(block: Block) {
        block.fetch.cancel()
        blocks.giveBack(block.memory)
    }

    private companion object {
        /** In bytes. Two of what the kernel asks for at once. */
        const val TOLERANCE = 256L shl 10

        /** How much has to be read in order before more is read than that. */
        const val ENOUGH = 256L shl 10
    }
}
