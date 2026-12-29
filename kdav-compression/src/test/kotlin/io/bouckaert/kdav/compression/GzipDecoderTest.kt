package io.bouckaert.kdav.compression

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What only some programs put into gzip. */
class GzipDecoderTest {
    private val encoded = ByteArrayOutputStream().also { stream ->
        GZIPOutputStream(stream).use { it.write("hello".toByteArray()) }
    }.toByteArray()

    /** A file with these [flags] and what they stand for. */
    private fun file(flags: Int, vararg optional: Int): ByteArray {
        val header = encoded.copyOf(10).also { it[3] = flags.toByte() }
        return header + optional.map { it.toByte() } + encoded.drop(10)
    }

    private fun decode(file: ByteArray, piece: Int): String = GzipDecoder().use { decoder ->
        val output = ByteBuffer.allocate(100)
        for (start in file.indices step piece) {
            assertFalse(decoder.isComplete)
            decoder.decode(ByteBuffer.wrap(file, start, minOf(piece, file.size - start)), output)
        }
        assertTrue(decoder.isComplete)
        String(output.array(), 0, output.position())
    }

    /** The name is there if somebody has used the program `gzip` for a file. */
    @Test
    fun `a file can have a name and more`() {
        val name = intArrayOf('a'.code, '.'.code, 0)
        val comment = intArrayOf(0)
        val extra = intArrayOf(3, 0, 0, 1, 0)
        val checksum = intArrayOf(1, 2)
        for (file in listOf(
            file(0), file(1), file(2, *checksum), file(4, *extra), file(4, 0, 0), file(8, *name), file(16, *comment),
            file(31, *extra, *name, *comment, *checksum),
        )) {
            for (piece in listOf(1, 3, file.size)) assertEquals("hello", decode(file, piece))
        }
    }

    /** Whoever does not know what a flag means cannot know where the content starts either. */
    @Test
    fun `flags without a meaning are refused`() {
        for (flag in listOf(0x20, 0x40, 0x80)) {
            assertFailsWith<CorruptContentException>("$flag") { decode(file(flag), piece = 100) }
        }
    }

    @Test
    fun `the checksum and the size have to be right`() {
        for (index in listOf(0, 1, 2, 10, 11, encoded.size - 8, encoded.size - 4)) {
            val wrong = encoded.clone().also { it[index] = (it[index] + 1).toByte() }
            assertFailsWith<CorruptContentException>("$index") { decode(wrong, wrong.size) }
        }
    }
}
