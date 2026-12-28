package io.bouckaert.kdav.compression

import java.nio.ByteBuffer

/** There can be several frames one after the other, which count as one (RFC 8878 section 3). */
internal class ZstdDecoder(private val library: ZstdLibrary) : Decoder {
    private val context = library.createDecoder()
    private val buffers = ZstdBuffers(library)
    override var isComplete = false
        private set

    /** Whether libzstd may have more to write than there was room for. */
    private var hasMore = false

    override fun decode(input: ByteBuffer, output: ByteBuffer) {
        while (input.hasRemaining() || hasMore) {
            val unread = input.remaining()
            val room = minOf(output.remaining(), ZstdBuffers.SIZE.toInt())
            val unwritten = output.remaining()
            isComplete = buffers.use(input, output) { to, from -> library.decompress(context, to, from) } == 0L
            val written = unwritten - output.remaining()
            hasMore = !isComplete && written == room
            if (written == 0 && input.remaining() == unread) return
        }
    }

    override fun close() = buffers.free { library.freeDecoder(context) }
}
