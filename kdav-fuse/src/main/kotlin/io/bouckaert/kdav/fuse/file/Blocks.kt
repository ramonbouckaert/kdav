package io.bouckaert.kdav.fuse.file

import java.nio.ByteBuffer

/**
 * Memory for what is read before a program asks for it, or written after. It is outside the heap, where the network
 * can use it directly, and is kept to be used again for as long as there is need for it. That is why there are only so
 * many blocks for everything.
 */
internal class Blocks(
    private var unused: Int = 16,
    private val allocate: (size: Int) -> ByteBuffer = ByteBuffer::allocateDirect,
) {
    private val free = ArrayDeque<ByteBuffer>()

    /** How many of these nobody has needed since [forgetUnneeded]. */
    private var unneeded = 0

    /** Null if there is no more. It works without too, but with more requests. */
    @Synchronized
    fun take(): ByteBuffer? {
        free.removeLastOrNull()?.let {
            unneeded = minOf(unneeded, free.size)
            return it
        }
        // It counts only once it is there, because there may be no memory for it.
        return if (unused > 0) allocate(SIZE).also { unused-- } else null
    }

    /** Nothing can use the [block] after this. */
    @Synchronized
    fun giveBack(block: ByteBuffer) {
        free.addLast(block.clear())
    }

    /** Leaves those to Java that nobody has needed since the last time. Returns whether there were any. */
    @Synchronized
    fun forgetUnneeded(): Boolean {
        val count = unneeded
        repeat(count) { free.removeFirst() }
        unused += count
        unneeded = free.size
        return count > 0
    }

    companion object {
        /** In bytes. */
        const val SIZE = 1 shl 20
    }
}
