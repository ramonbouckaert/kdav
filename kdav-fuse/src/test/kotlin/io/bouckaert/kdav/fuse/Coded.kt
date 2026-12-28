package io.bouckaert.kdav.fuse

import io.bouckaert.kdav.compression.Coding
import io.bouckaert.kdav.compression.Step
import java.nio.ByteBuffer

/** All of this [text] compressed. */
internal fun Coding.encoded(text: String): ByteArray {
    val content = text.toByteArray()
    val result = ByteBuffer.allocate(content.size + 1000)
    encoder().use { check(it.encode(ByteBuffer.wrap(content), result, Step.Finish)) }
    return result.array().copyOf(result.position())
}
