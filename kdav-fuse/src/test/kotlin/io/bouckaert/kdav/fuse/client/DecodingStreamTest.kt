package io.bouckaert.kdav.fuse.client

import io.bouckaert.kdav.compression.Coding
import io.bouckaert.kdav.fuse.encoded
import java.io.InputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DecodingStreamTest {
    /** Gives one byte at a time, like a very slow connection. */
    private class Slow(private val bytes: InputStream) : InputStream() {
        var isAtEnd = false
        var isClosed = false

        override fun read(): Int = bytes.read().also { isAtEnd = it < 0 }
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            bytes[offset] = read().also { if (it < 0) return -1 }.toByte()
            return 1
        }

        override fun close() {
            isClosed = true
        }
    }

    private val text = (1..5000).joinToString()

    @Test
    fun `it can be read in any pieces`() {
        for (coding in Coding.entries) for (size in listOf(1, 7, 100_000)) {
            val source = Slow(coding.encoded(text).inputStream())
            DecodingStream(source, coding).use { stream ->
                assertEquals(0, stream.read(ByteArray(0)))
                val result = StringBuilder()
                val bytes = ByteArray(size + 2)
                while (true) {
                    val count = stream.read(bytes, 1, size)
                    if (count < 0) break
                    result.append(String(bytes, 1, count))
                    assertEquals(listOf<Byte>(0, 0), listOf(bytes.first(), bytes.last()))
                }
                assertEquals(text, result.toString())
                assertTrue(source.isAtEnd, "Otherwise, the connection could not be used again")
                assertEquals(-1, stream.read())
                assertFalse(source.isClosed)
            }
            assertTrue(source.isClosed)
        }
    }

    @Test
    fun `it can be read byte by byte`() {
        for (coding in Coding.entries) DecodingStream(coding.encoded("é").inputStream(), coding).use {
            assertEquals(listOf(0xC3, 0xA9, -1), List(3) { _ -> it.read() })
        }
    }
}
