package io.bouckaert.kdav.compression

import java.nio.ByteBuffer

/** Compresses something that has this [size] in bytes, if that is known. */
internal class ZstdEncoder(private val library: ZstdLibrary, size: Long?) : Encoder {
    private val context = library.createEncoder(size)
    private val buffers = ZstdBuffers(library)

    override fun encode(input: ByteBuffer, output: ByteBuffer, step: Step): Boolean {
        do {
            // The step is only for what comes last.
            val current = if (input.remaining() <= ZstdBuffers.SIZE) step else Step.Continue
            val left = buffers.use(input, output) { to, from -> library.compress(context, to, from, current) }
            if (!input.hasRemaining() && (step == Step.Continue || left == 0L)) return true
        } while (output.hasRemaining())
        return false
    }

    override fun close() = buffers.free { library.freeEncoder(context) }
}
