package io.bouckaert.kdav.compression

import java.nio.ByteBuffer

/** Undoes what an [Encoder] has done, piece by piece. Only one thread at a time can use it, but that can change. */
public interface Decoder : AutoCloseable {
    /** Whether what has been read so far can be everything. If nothing more comes and this is false, it was cut off. */
    public val isComplete: Boolean

    /**
     * Reads the [input] and writes to the [output], until all is read and nothing is left to write, or until there is
     * no more room. If there was none left, this has to be called again, even if all is read. Throws
     * [CorruptContentException] if the input is not valid.
     */
    public fun decode(input: ByteBuffer, output: ByteBuffer)

    /** Frees memory that is not Java's. */
    override fun close()
}
