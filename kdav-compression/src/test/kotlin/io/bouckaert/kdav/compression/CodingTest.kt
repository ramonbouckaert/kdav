package io.bouckaert.kdav.compression

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What both ways to compress have in common. */
class CodingTest {
    private val text = (1..60_000).joinToString("\n") { "$it: ${it * 7919 % 1000}" }.toByteArray()
    private val contents =
        listOf(ByteArray(0), "hello".toByteArray(), text, Random(1).nextBytes(300_000), ByteArray(1 shl 20))

    /** Compresses all of the [content] in pieces, with only so much [room] at once. */
    private fun Coding.encode(
        content: ByteArray,
        piece: Int = content.size,
        room: Int = 10_000,
        size: Long? = null,
        step: Step = Step.Continue,
    ): ByteArray = encoder(size).use { encoder ->
        val result = ByteArrayOutputStream()
        val output = ByteBuffer.allocate(room)
        fun encode(input: ByteBuffer, step: Step) {
            do {
                val isDone = encoder.encode(input, output.clear(), step)
                result.write(output.array(), 0, output.position())
            } while (!isDone)
            assertFalse(input.hasRemaining())
        }
        for (start in content.indices step maxOf(piece, 1)) {
            encode(ByteBuffer.wrap(content, start, minOf(piece, content.size - start)), step)
        }
        encode(ByteBuffer.allocate(0), Step.Finish)
        result.toByteArray()
    }

    /** Undoes that in pieces, with only so much [room] at once. Null if there should be more. */
    private fun Coding.decode(encoded: ByteArray, piece: Int = encoded.size, room: Int = 10_000): ByteArray? =
        decoder().use { decoder ->
            val result = ByteArrayOutputStream()
            val output = ByteBuffer.allocate(room)
            for (start in encoded.indices step maxOf(piece, 1)) {
                // Java's client for HTTP gives buffers that cannot be written to.
                val input = ByteBuffer.wrap(encoded, start, minOf(piece, encoded.size - start)).asReadOnlyBuffer()
                do {
                    decoder.decode(input, output.clear())
                    result.write(output.array(), 0, output.position())
                } while (!output.hasRemaining())
                assertFalse(input.hasRemaining())
            }
            result.toByteArray().takeIf { decoder.isComplete }
        }

    @Test
    fun `both are there, and the best comes first`() {
        assertEquals(listOf(Coding.Zstd, Coding.Gzip), Coding.available)
        assertEquals(listOf("zstd", "gzip"), Coding.available.map { it.label })
        assertEquals(listOf("kdav-zstd", "kdav-gzip"), Coding.available.map { it.rangeUnit })
    }

    @Test
    fun `they are found by all of their names`() {
        for (name in listOf("gzip", "GZip", "x-gzip", "X-GZIP")) assertEquals(Coding.Gzip, Coding.find(name))
        for (name in listOf("zstd", "ZSTD")) assertEquals(Coding.Zstd, Coding.find(name))
        for (name in listOf("", "br", "identity", "x-zstd", "zstd ")) assertNull(Coding.find(name))
    }

    @Test
    fun `everything is the same afterwards, however it is divided`() {
        for (coding in Coding.entries) for (content in contents) for (piece in listOf(1000, 65_536, content.size)) {
            val encoded = coding.encode(content, piece)
            assertContentEquals(encoded, coding.encode(content, piece, room = 77), "$coding ${content.size}")
            assertContentEquals(content, coding.decode(encoded), "$coding ${content.size}")
            assertContentEquals(content, coding.decode(encoded, piece = 100, room = 99), "$coding ${content.size}")
            assertContentEquals(content, coding.decode(coding.encode(content, piece, size = content.size.toLong())))
        }
    }

    @Test
    fun `it becomes smaller if it can`() {
        for (coding in Coding.entries) {
            assertTrue(coding.encode(text).size < text.size / 3)
            assertTrue(coding.encode(ByteArray(1 shl 20)).size < 6000)
            assertTrue(coding.encode(Random(1).nextBytes(1 shl 20)).size < (1 shl 20) + 1000)
        }
    }

    @Test
    fun `what was flushed can be read before the rest comes`() {
        for (coding in Coding.entries) coding.encoder().use { encoder ->
            coding.decoder().use { decoder ->
                for (piece in listOf("hello", "", "x".repeat(100_000), " world")) {
                    val encoded = ByteBuffer.allocate(20_000)
                    assertTrue(encoder.encode(ByteBuffer.wrap(piece.toByteArray()), encoded, Step.Flush))
                    val decoded = ByteBuffer.allocate(200_000)
                    decoder.decode(encoded.flip(), decoded)
                    assertEquals(piece, String(decoded.array(), 0, decoded.position()))
                    assertFalse(decoder.isComplete)
                }
            }
            assertContentEquals(text, coding.decode(coding.encode(text, piece = 999, room = 10, step = Step.Flush)))
        }
    }

    @Test
    fun `the end is reached without any room left`() {
        for (coding in Coding.entries) for (content in contents.drop(1)) coding.decoder().use { decoder ->
            val output = ByteBuffer.allocate(content.size)
            val input = ByteBuffer.wrap(coding.encode(content))
            decoder.decode(input, output)
            val extra = ByteBuffer.allocate(1)
            decoder.decode(input, extra)
            assertEquals(0, extra.position())
            assertTrue(decoder.isComplete)
            assertContentEquals(content, output.array())
        }
    }

    @Test
    fun `several one after the other count as one`() {
        for (coding in Coding.entries) {
            val encoded = coding.encode("hello".toByteArray()) + coding.encode(ByteArray(0)) + coding.encode(text)
            for (piece in listOf(1, encoded.size)) {
                assertContentEquals("hello".toByteArray() + text, coding.decode(encoded, piece))
            }
        }
    }

    @Test
    fun `it is noticed if something is missing`() {
        for (coding in Coding.entries) {
            val encoded = coding.encode("hello".toByteArray())
            for (size in encoded.indices) {
                assertNull(coding.decode(encoded.copyOf(size)), "$coding $size")
                if (size > 0) assertNull(coding.decode(encoded + encoded.copyOf(size)), "$coding $size")
            }
        }
    }

    @Test
    fun `something else is not accepted`() {
        for (coding in Coding.entries) {
            val encoded = coding.encode("hello".toByteArray())
            for (wrong in listOf(text, encoded + text, Coding.entries.first { it != coding }.encode(text))) {
                assertFailsWith<CorruptContentException> { coding.decode(wrong) }
            }
        }
    }

    @Test
    fun `it can be closed twice, but not used after that`() {
        for (coding in Coding.entries) {
            val encoder = coding.encoder()
            val decoder = coding.decoder()
            repeat(2) {
                encoder.close()
                decoder.close()
            }
            val one = ByteBuffer.allocate(1)
            assertFailsWith<Exception> { encoder.encode(one.duplicate(), ByteBuffer.allocate(100), Step.Finish) }
            if (coding == Coding.Zstd) assertFailsWith<IllegalStateException> { decoder.decode(one, one.duplicate()) }
        }
    }

    @Test
    fun `gzip is that of others`() {
        assertContentEquals(text, GZIPInputStream(ByteArrayInputStream(Coding.Gzip.encode(text))).readAllBytes())
        val other = ByteArrayOutputStream().also { stream -> GZIPOutputStream(stream).use { it.write(text) } }
        assertContentEquals(text, Coding.Gzip.decode(other.toByteArray()))
    }
}
