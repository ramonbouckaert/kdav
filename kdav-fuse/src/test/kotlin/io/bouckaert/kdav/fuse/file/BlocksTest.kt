package io.bouckaert.kdav.fuse.file

import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class BlocksTest {
    @Test
    fun `there are only so many, and they are used again`() {
        val blocks = Blocks(2)
        val first = assertNotNull(blocks.take())
        assertNotNull(blocks.take())
        repeat(3) { assertNull(blocks.take()) }
        first.position(5)
        blocks.giveBack(first)
        assertSame(first, blocks.take())
        assertEquals(Blocks.SIZE, first.remaining())
        assertNull(blocks.take())
    }

    @Test
    fun `one that there was no memory for is not lost`() {
        var hasMemory = false
        val blocks = Blocks(1) { if (hasMemory) ByteBuffer.allocate(it) else throw OutOfMemoryError() }
        repeat(2) { assertFailsWith<OutOfMemoryError> { blocks.take() } }
        hasMemory = true
        assertNotNull(blocks.take())
        assertNull(blocks.take())
    }

    @Test
    fun `those that nobody needs for a while are forgotten`() {
        val blocks = Blocks(3)
        val (first, second, third) = List(3) { assertNotNull(blocks.take()) }
        assertFalse(blocks.forgetUnneeded(), "all are in use")
        listOf(first, second, third).forEach(blocks::giveBack)
        assertFalse(blocks.forgetUnneeded(), "they were in use until now")
        assertSame(third, blocks.take())
        blocks.giveBack(third)
        assertTrue(blocks.forgetUnneeded(), "one was enough")
        assertSame(third, blocks.take())
        val others = List(2) { assertNotNull(blocks.take()) }
        assertTrue(others.none { it === first || it === second })
        assertNull(blocks.take(), "there are still only so many")
    }
}
