package io.bouckaert.kdav.fuse.client

import io.bouckaert.kdav.compression.Coding
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer

/**
 * Reads what was compressed with a [coding] from its [source]. The end of this comes only after the end of that,
 * because the connection can be used again only if everything has been read.
 */
internal class DecodingStream(private val source: InputStream, coding: Coding) : InputStream() {
    private val decoder = coding.decoder()
    private val encoded = ByteBuffer.allocate(SIZE).limit(0)

    /** Whether the decoder can have more to write than there was room for. */
    private var hasMore = false

    override fun read(): Int {
        val byte = ByteArray(1)
        return if (read(byte, 0, 1) < 0) -1 else byte[0].toInt() and 0xff
    }

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val content = ByteBuffer.wrap(bytes, offset, length)
        while (true) {
            if (hasMore || encoded.hasRemaining()) decoder.decode(encoded, content)
            hasMore = !content.hasRemaining()
            if (content.position() > offset) return content.position() - offset
            val count = source.read(encoded.array())
            if (count < 0) return if (decoder.isComplete) -1 else throw IOException("The answer ends too early")
            encoded.position(0).limit(count)
        }
    }

    override fun close() = source.use { decoder.close() }

    private companion object {
        /** In bytes. */
        const val SIZE = 16 shl 10
    }
}
