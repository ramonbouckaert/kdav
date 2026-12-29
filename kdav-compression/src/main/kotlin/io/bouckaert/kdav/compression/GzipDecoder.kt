package io.bouckaert.kdav.compression

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * Java's own class for this can only read from a stream, which would have to wait for the network. There can be several
 * files one after the other, which count as one (RFC 1952 section 2.2).
 */
internal class GzipDecoder : Decoder {
    /**
     * What a file consists of, in this order (RFC 1952 section 2.3). Something with a [flag] is only there if the
     * header has that. If the [size] is 0, it is different each time.
     */
    private enum class Part(val size: Int = 0, val flag: Int = 0) {
        Header(size = 10),
        ExtraSize(size = 2, flag = 4),
        Extra(flag = 4),
        Name(flag = 8),
        Comment(flag = 16),
        HeaderChecksum(size = 2, flag = 2),
        Content,
        Trailer(size = 8),
    }

    private val inflater = Inflater(true)
    private val checksum = CRC32()

    /** What is read next. */
    private var part = Part.Header

    /** What has been read of that, if it has a size. */
    private val field = ByteBuffer.allocate(Part.Header.size).order(ByteOrder.LITTLE_ENDIAN)
    private var flags = 0

    /** How many bytes are left of [Part.Extra]. */
    private var extra = 0
    override var isComplete = false
        private set

    override fun decode(input: ByteBuffer, output: ByteBuffer) {
        while (true) {
            if (part == Part.Content) {
                if (!inflate(input, output)) return
            } else {
                if (!input.hasRemaining()) return
                isComplete = false
                if (isEnd(input.get())) endPart()
            }
        }
    }

    /** Returns whether this was the end of the compressed content. */
    private fun inflate(input: ByteBuffer, output: ByteBuffer): Boolean {
        val content = output.duplicate()
        inflater.setInput(input)
        try {
            inflater.inflate(output)
        } catch (e: DataFormatException) {
            throw CorruptContentException("The content is not valid gzip", e)
        }
        checksum.update(content.limit(output.position()))
        if (inflater.finished()) part = Part.Trailer
        return inflater.finished()
    }

    /** Reads a [byte] of the current part, and returns whether it was the last. */
    private fun isEnd(byte: Byte): Boolean = when (part) {
        Part.Extra -> --extra == 0
        Part.Name, Part.Comment -> byte == 0.toByte()
        else -> field.put(byte).position() == part.size
    }

    private fun endPart() {
        when (part) {
            Part.Header -> startFile()
            Part.ExtraSize -> extra = field.getShort(0).toInt() and 0xffff
            Part.Trailer -> return endFile()
            else -> Unit
        }
        field.clear()
        part = Part.entries.first { it > part && isThere(it) }
    }

    private fun isThere(part: Part): Boolean =
        (part.flag == 0 || part.flag and flags != 0) && (part != Part.Extra || extra > 0)

    private fun startFile() {
        if (field.getShort(0) != MAGIC || field.get(2) != DEFLATE) throw CorruptContentException("This is not gzip")
        flags = field.get(3).toInt()
        // There could be more before the content that nobody here knows about (RFC 1952 section 2.3.1.2).
        if (flags and RESERVED_FLAGS != 0) throw CorruptContentException("This is a newer kind of gzip")
        inflater.reset()
        checksum.reset()
    }

    private fun endFile() {
        val isRight = field.getInt(0) == checksum.value.toInt() && field.getInt(4) == inflater.bytesWritten.toInt()
        if (!isRight) throw CorruptContentException("The content has another checksum than it should")
        field.clear()
        part = Part.Header
        isComplete = true
    }

    override fun close() = inflater.end()

    private companion object {
        /** The first two bytes, in the order of the file. */
        const val MAGIC = 0x8b1f.toShort()

        /** The only method that there is. */
        const val DEFLATE: Byte = 8

        const val RESERVED_FLAGS = 0xe0
    }
}
