package io.bouckaert.kdav.fuse.file

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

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
}
