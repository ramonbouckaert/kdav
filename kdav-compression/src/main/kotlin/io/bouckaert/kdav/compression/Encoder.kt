package io.bouckaert.kdav.compression

import java.nio.ByteBuffer

/** Compresses something piece by piece. Only one thread at a time can use it, but that can change. */
public interface Encoder : AutoCloseable {
    /**
     * Reads the [input] and writes to the [output]. Returns false if there was not enough room for all that the [step]
     * asks for. Then this has to be called again with the rest of the input and with more room.
     */
    public fun encode(input: ByteBuffer, output: ByteBuffer, step: Step): Boolean

    /** Frees memory that is not Java's. */
    override fun close()
}
