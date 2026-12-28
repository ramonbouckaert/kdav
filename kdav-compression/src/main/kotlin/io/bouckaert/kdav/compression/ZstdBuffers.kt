package io.bouckaert.kdav.compression

import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.nio.ByteBuffer

/** Memory through which content goes to libzstd and back. It cannot use that of Java, which moves things around. */
internal class ZstdBuffers(private val library: ZstdLibrary) {
    private val memory = library.allocate(2 * (STRUCTURE_SIZE + SIZE))
    private val input = memory.asSlice(0, STRUCTURE_SIZE)
    private val output = memory.asSlice(STRUCTURE_SIZE, STRUCTURE_SIZE)
    private val inputContent = memory.asSlice(2 * STRUCTURE_SIZE, SIZE)
    private val outputContent = memory.asSlice(2 * STRUCTURE_SIZE + SIZE, SIZE)
    private var isFreed = false

    init {
        input.set(ADDRESS, 0, inputContent)
        output.set(ADDRESS, 0, outputContent)
    }

    /**
     * Calls a [function] of libzstd that reads [from] one buffer and writes [to] the other. It gets only a part of them
     * if they are large. Returns what the function does.
     */
    fun use(
        from: ByteBuffer,
        to: ByteBuffer,
        function: (output: MemorySegment, input: MemorySegment) -> Long,
    ): Long {
        check(!isFreed) // or this would write to memory that something else has by now
        val count = minOf(from.remaining(), SIZE.toInt())
        inputContent.asByteBuffer().put(from.slice(from.position(), count))
        input.prepare(count)
        output.prepare(minOf(to.remaining(), SIZE.toInt()))
        val result = function(output, input)
        from.position(from.position() + input.position)
        to.put(outputContent.asSlice(0, output.position.toLong()).asByteBuffer())
        return result
    }

    private fun MemorySegment.prepare(size: Int) {
        set(JAVA_LONG, SIZE_OFFSET, size.toLong())
        set(JAVA_LONG, POSITION_OFFSET, 0)
    }

    private val MemorySegment.position get() = get(JAVA_LONG, POSITION_OFFSET).toInt()

    /** Frees the memory, and does what else is needed for that with [alsoFree]. The second time, this does nothing. */
    fun free(alsoFree: () -> Unit) {
        if (isFreed) return
        isFreed = true
        library.free(memory)
        alsoFree()
    }

    companion object {
        /** In bytes, in each direction. */
        const val SIZE = 32L shl 10

        /** Both `ZSTD_inBuffer` and `ZSTD_outBuffer` have an address, a size and a position. */
        private const val STRUCTURE_SIZE = 24L
        private const val SIZE_OFFSET = 8L
        private const val POSITION_OFFSET = 16L
    }
}
