package io.bouckaert.kdav.fuse.client

import io.bouckaert.kdav.compression.Coding
import io.bouckaert.kdav.compression.Step
import java.nio.ByteBuffer

/** In bytes. Less than this fits into one packet anyway. */
private const val WORTH_IT = 1024

/**
 * Compresses the rest of [content] into [memory], and returns that part of it. Null if this would save less than an
 * eighth, as with most pictures and films. Then the content can just as well be sent as it is.
 */
internal fun Coding.compress(content: ByteBuffer, memory: ByteBuffer): ByteBuffer? {
    val size = content.remaining()
    if (size < WORTH_IT) return null
    val result = memory.duplicate().clear()
    result.limit(minOf(result.capacity(), size - size / 8))
    val fits = encoder(size.toLong()).use { it.encode(content.duplicate(), result, Step.Finish) }
    return if (fits) result.flip() else null
}
