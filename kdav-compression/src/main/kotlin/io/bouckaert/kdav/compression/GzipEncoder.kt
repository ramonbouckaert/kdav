package io.bouckaert.kdav.compression

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater

/** Java's own class for this can only write to a stream, which would have to wait for the network. */
internal class GzipEncoder : Encoder {
    private val deflater = Deflater(LEVEL, true)
    private val checksum = CRC32()

    /** What is before or after the compressed content, and has not been written yet. */
    private var unwritten = ByteBuffer.wrap(header)
    private var isAtEnd = false

    override fun encode(input: ByteBuffer, output: ByteBuffer, step: Step): Boolean {
        if (!writeRest(output)) return false
        if (isAtEnd) return true
        val content = input.duplicate()
        deflater.setInput(input)
        if (step == Step.Finish) deflater.finish()
        val isDone = deflate(output, step)
        checksum.update(content.limit(input.position()))
        if (!deflater.finished()) return isDone
        isAtEnd = true
        // RFC 1952 section 2.3.1. The size is without what does not fit in 32 bits.
        unwritten = ByteBuffer.allocate(TRAILER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(checksum.value.toInt()).putInt(deflater.bytesRead.toInt()).flip()
        return writeRest(output)
    }

    /** Java does everything in one go, unless there is no room. */
    private fun deflate(output: ByteBuffer, step: Step): Boolean {
        deflater.deflate(output, if (step == Step.Flush) Deflater.SYNC_FLUSH else Deflater.NO_FLUSH)
        return output.hasRemaining()
    }

    private fun writeRest(output: ByteBuffer): Boolean {
        val count = minOf(unwritten.remaining(), output.remaining())
        output.put(unwritten.slice(unwritten.position(), count))
        unwritten.position(unwritten.position() + count)
        return !unwritten.hasRemaining()
    }

    override fun close() = deflater.end()

    private companion object {
        /** More takes much longer, and saves only a few percent. */
        const val LEVEL = 4
        const val TRAILER_SIZE = 8

        /** The two bytes that stand for gzip, its only method, and nothing that is optional (RFC 1952 section 2.3). */
        val header = byteArrayOf(0x1f, 0x8b.toByte(), Deflater.DEFLATED.toByte(), 0, 0, 0, 0, 0, 0, UNKNOWN_SYSTEM)
        const val UNKNOWN_SYSTEM: Byte = -1
    }
}
