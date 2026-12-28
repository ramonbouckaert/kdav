package io.bouckaert.kdav.fuse.client

import io.bouckaert.kdav.compression.Coding
import java.nio.ByteBuffer
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class CompressTest {
    private fun compress(coding: Coding, content: ByteArray, memory: Int = 1 shl 20): ByteBuffer? {
        val buffer = ByteBuffer.allocate(content.size + 7).position(7).put(content).position(7)
        // What was there before does not matter.
        return coding.compress(buffer, ByteBuffer.allocateDirect(memory).position(memory / 2))
            .also { assertEquals(content.size, buffer.remaining(), "It can still be sent as it is") }
    }

    @Test
    fun `only what becomes much smaller is compressed`() {
        for (coding in Coding.entries) {
            val text = "0123456789".repeat(1000).toByteArray()
            val compressed = assertNotNull(compress(coding, text))
            val result = ByteBuffer.allocate(text.size)
            coding.decoder().use { it.decode(compressed, result) }
            assertEquals(ByteBuffer.wrap(text), result.flip())

            assertNull(compress(coding, Random(1).nextBytes(100_000)))
            assertNull(compress(coding, ByteArray(1023)))
            assertNotNull(compress(coding, ByteArray(1024)))
            // An eighth is not enough, but a quarter is.
            assertNull(compress(coding, Random(1).nextBytes(90_000) + ByteArray(10_000)))
            assertNotNull(compress(coding, Random(1).nextBytes(75_000) + ByteArray(25_000)))
        }
    }

    @Test
    fun `it has to fit into the memory`() {
        for (coding in Coding.entries) {
            val content = Random(1).nextBytes(5000) + ByteArray(20_000)
            assertNull(compress(coding, content, memory = 5000))
            assertNotNull(compress(coding, content, memory = 6000))
        }
    }
}
