package io.bouckaert.kdav.fuse.file

import java.nio.ByteBuffer

/**
 * Memory for what is read before a program asks for it, or written after. It is outside the heap, where the network
 * can use it directly, and is kept to be used again. That is why there are only so many blocks for everything.
 */
internal class Blocks(
    private var unused: Int = 16,
    private val allocate: (size: Int) -> ByteBuffer = ByteBuffer::allocateDirect,
) {
    private val free = ArrayDeque<ByteBuffer>()

    /** Null if there is no more. It works without too, but with more requests. */
    @Synchronized
    fun take(): ByteBuffer? {
        free.removeLastOrNull()?.let { return it }
        return if (unused-- > 0) allocate(SIZE) else null.also { unused = 0 }
    }

    /** Nothing can use the [block] after this. */
    @Synchronized
    fun giveBack(block: ByteBuffer) {
        free.addLast(block.clear())
    }

    companion object {
        /** In bytes. */
        const val SIZE = 1 shl 20
    }
}
