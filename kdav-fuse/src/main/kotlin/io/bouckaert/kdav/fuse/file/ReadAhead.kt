package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Fetch
import io.bouckaert.kdav.fuse.client.Part
import io.bouckaert.kdav.fuse.client.WebDavClient
import java.nio.ByteBuffer
import java.time.Duration

/**
 * Reads a file for one program. If the program reads all of it from the start, or a large part, this asks the server
 * for more than it needs at the moment. Many small requests would take longer, and more of the processor.
 *
 * The kernel sends two reads of one program at the same time, each of up to 1 MiB, so they do not arrive exactly in
 * order. Whatever has been asked for must not be asked for again because of that. The [start] can have come already,
 * when the file was opened.
 */
internal class ReadAhead(
    private val client: WebDavClient,
    private val blocks: Blocks,
    private var start: Start? = null,
    private val now: () -> Long = System::nanoTime,
) {
    /** A part of the version [etag] that starts at [start]. */
    private inner class Block(val etag: String, val start: Long, val memory: ByteBuffer, val fetch: Fetch) {
        val end = start + Blocks.SIZE

        /** How many reads wait for this or copy from it. Until there are none, the memory cannot be used again. */
        var users = 0

        @Volatile
        private var arrival = now()

        /** Whether the file cannot have become longer since, as far as programs may notice. */
        val isCurrent get() = now() - arrival < CURRENT

        init {
            fetch.part.whenComplete { _, _ -> arrival = now() }
        }

        fun has(offset: Long) = offset in start..<end
    }

    /** One after the other, without gaps. */
    private val ahead = ArrayDeque<Block>()

    /** How long the file is. Null until a block has arrived. */
    private var size: Long? = null

    /** Where the last read ended, and how many bytes have been read in order until there. */
    private var end = 0L
    private var inOrder = 0L

    /** When that was. */
    private var time = now()

    /** Fills [memory] from the version [etag], and returns how many bytes there were. */
    fun read(path: String, etag: String, offset: Long, memory: ByteBuffer): Int {
        val first = memory.position()
        follow(offset, memory.remaining())
        var isEnd = copyStart(etag, offset, memory)
        while (memory.hasRemaining() && !isEnd) {
            val copied = memory.position() - first
            val block = blockFor(path, etag, offset + copied, memory.remaining())
            val part = block?.fetch?.await()
            if (block != null) copy(block, part, path, offset + copied, memory)
            val total = memory.position() - first
            isEnd = block != null && part != null && part.isEnd && block.isCurrent &&
                offset + total == block.start + part.length
            // There is no block, or it has less than it should. This also makes sure where the end of the file is.
            if (total == copied && !isEnd) return copied + client.read(path, etag, offset + copied, memory).length
        }
        return memory.position() - first
    }

    /** Finds out whether the program reads in order. */
    @Synchronized
    private fun follow(offset: Long, count: Int) {
        val tolerance = 2L * maxOf(count, SMALL)
        val isInOrder = offset in end - tolerance..end + tolerance
        inOrder = if (isInOrder) inOrder + count else count.toLong()
        end = if (isInOrder) maxOf(end, offset + count) else offset + count
        time = now()
        // Nothing will be read from these anymore.
        while (ahead.size > 1 && ahead.first().end + tolerance <= offset) drop(ahead.removeFirst())
    }

    /** Copies what there is of the [start], and returns whether that was the end of the file. */
    @Synchronized
    private fun copyStart(etag: String, offset: Long, memory: ByteBuffer): Boolean {
        val opening = start?.takeIf { it.isCurrent }?.await()?.takeIf { it.attributes.etag == etag }
        // It is used once. If the program starts again, it should get what there is then.
        if (opening == null) forgetStart()
        if (opening == null || offset >= opening.content.limit()) return false
        val count = minOf(memory.remaining(), opening.content.limit() - offset.toInt())
        memory.put(opening.content.slice(offset.toInt(), count))
        val next = offset + count
        if (next == opening.content.limit().toLong()) forgetStart()
        return next == opening.attributes.size
    }

    /** The block that has what is at [offset], also if it is still on its way. After it, [copy] must be called. */
    @Synchronized
    private fun blockFor(path: String, etag: String, offset: Long, count: Int): Block? {
        if (ahead.any { it.etag != etag }) forget()
        val block = ahead.find { it.has(offset) } ?: newBlockFor(path, etag, offset) ?: return null
        block.users++
        goOn(path, block, offset + count)
        return block
    }

    private fun newBlockFor(path: String, etag: String, offset: Long): Block? {
        if (inOrder < ENOUGH || size.let { it != null && offset >= it }) return null
        val isNear = ahead.isNotEmpty() && offset in ahead.first().start - NEAR..<ahead.last().end + NEAR
        when {
            !isNear -> {
                forget()
                return start(path, etag, offset)
            }
            // This one is late, and the next ones will find a block again.
            offset < ahead.first().start -> return null
            else -> while (!ahead.last().has(offset)) start(path, etag, ahead.last().end) ?: return null
        }
        return ahead.last()
    }

    private fun start(path: String, etag: String, offset: Long): Block? {
        while (ahead.size >= MAX_BLOCKS) drop(ahead.removeFirst())
        val memory = blocks.take() ?: return null
        return Block(etag, offset, memory, client.startReading(path, etag, offset, memory.duplicate())).also(ahead::add)
    }

    /** Asks for the next block if a read until [end] has come that far in the last one, and the file has more. */
    private fun goOn(path: String, block: Block, end: Long) {
        val hasMore = size.let { it != null && block.end < it }
        if (hasMore && block == ahead.lastOrNull() && end > block.start + Blocks.SIZE / 2) {
            start(path, block.etag, block.end)
        }
    }

    /** Copies what [block] has at [offset] to [memory]. That is nothing if its [part] has not come. */
    @Synchronized
    private fun copy(block: Block, part: Part?, path: String, offset: Long, memory: ByteBuffer) {
        if (part == null) {
            forget()
        } else {
            val from = (offset - block.start).toInt()
            val count = minOf(memory.remaining(), part.length - from).coerceAtLeast(0)
            memory.put(block.memory.slice(minOf(from, part.length), count))
            if (block in ahead) {
                size = part.size ?: Long.MAX_VALUE
                goOn(path, block, offset + count)
            }
        }
        if (--block.users == 0 && block !in ahead) free(block)
    }

    /** Forgets everything that has been read, because the file has changed or nobody reads it anymore. */
    @Synchronized
    fun clear() {
        forgetStart()
        forget()
    }

    /** Like [clear] if the program has read nothing for a while. If it goes on, this asks for the same again. */
    @Synchronized
    fun forgetOld() {
        if (now() - time >= REMEMBERED) clear()
    }

    private fun forgetStart() {
        start?.forget()
        start = null
    }

    private fun forget() {
        size = null
        while (ahead.isNotEmpty()) drop(ahead.removeFirst())
    }

    /** Whoever still waits for the [block] gets it, because otherwise it would have to come once more. */
    private fun drop(block: Block) {
        if (block.users == 0) free(block)
    }

    private fun free(block: Block) {
        block.fetch.cancel()
        blocks.giveBack(block.memory)
    }

    private companion object {
        /** In bytes. Most reads of the kernel are not larger. */
        const val SMALL = 128 shl 10

        /** How far from the blocks a read of the kernel can be that belongs to them: two of the largest. */
        const val NEAR = 2L shl 20

        /** How much has to be read in order before more is read than that. */
        const val ENOUGH = 256L shl 10

        /** Two that the kernel reads from at the same time, and the next one. */
        const val MAX_BLOCKS = 3

        /** In nanoseconds. */
        val CURRENT = Duration.ofSeconds(1).toNanos()

        /** Longer than it takes to play a block of music. */
        val REMEMBERED = Duration.ofMinutes(2).toNanos()
    }
}
