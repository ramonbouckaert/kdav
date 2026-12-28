package io.bouckaert.kdav.compression

import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Whether the library on this computer can be used, and what it is told. */
class ZstdLibraryTest {
    @Test
    fun `it is not used if it is not there, or something else`() {
        assertNotNull(ZstdLibrary.load("libzstd.so.1"))
        assertNull(ZstdLibrary.load("libzstd.so.0"))
        assertNull(ZstdLibrary.load("libm.so.6")) // has none of the functions, like a very old version
    }

    /** RFC 8878 section 3.1.1.1: how much memory it needs is in the third byte of the descriptor, or the size is. */
    @Test
    fun `it needs little memory`() {
        val output = ByteBuffer.allocate(1 shl 20)
        ZstdEncoder(ZstdLibrary.required, size = null).use {
            assertTrue(it.encode(ByteBuffer.allocate(4 shl 20), output, Step.Finish))
        }
        assertEquals(0, output.get(4).toInt() and 0x20) // or the size would be there instead
        val window = 1 shl (10 + (output.get(5).toInt() and 0xff shr 3))
        assertEquals(512 shl 10, window)
    }

    /** RFC 9659 section 3 forbids this one, because it needs 16 MiB. */
    @Test
    fun `it refuses what needs too much memory`() {
        val frame = byteArrayOf(0x28, 0xB5.toByte(), 0x2F, 0xFD.toByte(), 0, 0x70)
        ZstdDecoder(ZstdLibrary.required).use {
            assertFailsWith<CorruptContentException> { it.decode(ByteBuffer.wrap(frame), ByteBuffer.allocate(1)) }
        }
        val allowed = frame.clone().also { it[5] = 0x68 } + byteArrayOf(1, 0, 0) // with an empty block at the end
        ZstdDecoder(ZstdLibrary.required).use {
            it.decode(ByteBuffer.wrap(allowed), ByteBuffer.allocate(1))
            assertTrue(it.isComplete)
        }
    }

    @Test
    fun `it has to get as much as announced`() {
        ZstdEncoder(ZstdLibrary.required, size = 5).use {
            val output = ByteBuffer.allocate(100)
            it.encode(ByteBuffer.allocate(4), output, Step.Continue)
            assertFailsWith<IllegalStateException> { it.encode(ByteBuffer.allocate(0), output, Step.Finish) }
        }
    }
}
