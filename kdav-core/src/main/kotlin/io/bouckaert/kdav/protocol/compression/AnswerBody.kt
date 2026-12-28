package io.bouckaert.kdav.protocol.compression

import io.bouckaert.kdav.compression.Encoder
import io.bouckaert.kdav.compression.Step
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writeStringUtf8
import java.nio.ByteBuffer

/**
 * The body of an answer while it is written. It is compressed by the [encoder], if there is one, before it goes to the
 * [channel]. If the client is slow, everything here waits for it without keeping a thread.
 */
internal class AnswerBody(private val channel: ByteWriteChannel, private val encoder: Encoder?) {
    private val encoded = ByteBuffer.allocate(if (encoder == null) 0 else SIZE)

    suspend fun write(text: String) {
        if (encoder == null) channel.writeStringUtf8(text)
        else encode(ByteBuffer.wrap(text.toByteArray()), Step.Continue)
    }

    /** Writes the first [count] of these [bytes]. */
    suspend fun write(bytes: ByteArray, count: Int = bytes.size) {
        if (encoder == null) channel.writeFully(bytes, 0, count)
        else encode(ByteBuffer.wrap(bytes, 0, count), Step.Continue)
    }

    /** Sends what has been written, although there will be more. */
    suspend fun flush() {
        encode(nothing, Step.Flush)
        channel.flush()
    }

    /** Without this, the client can tell that something is missing. */
    suspend fun finish() = encode(nothing, Step.Finish)

    private suspend fun encode(content: ByteBuffer, step: Step) {
        if (encoder == null) return
        do {
            val isDone = encoder.encode(content, encoded.clear(), step)
            if (encoded.position() > 0) {
                channel.writeFully(encoded.array(), 0, encoded.position())
                // Ktor would wait for a mebibyte, and that can be the names of tens of thousands of files.
                channel.flush()
            }
        } while (!isDone)
    }

    private companion object {
        /** In bytes. */
        const val SIZE = 32 * 1024
        val nothing: ByteBuffer = ByteBuffer.allocate(0)
    }
}
