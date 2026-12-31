package io.bouckaert.kdav.fuse.file

import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WalkTest {
    private var now = 0L
    private val walk = Walk(first = 2) { now }
    private val succession = Succession((10..40).map { "$it" })

    /** The program needs so many [milliseconds] until it gets to the file with this [name]. */
    private fun next(name: Int, milliseconds: Long = 1, succession: Succession? = this.succession): List<Int> {
        now += Duration.ofMillis(milliseconds).toNanos()
        return walk.next("$name", succession).map { it.toInt() }
    }

    /** What it needs later would be too old by then. */
    @Test
    fun `a program needs as many files soon as it can use within a second`() {
        assertEquals(listOf(11, 12), next(10), "nobody knows how fast it is")
        assertEquals(listOf(12, 13), next(11, 500))
        assertEquals(listOf(13, 14, 15), next(12, 300))
        assertEquals((14..21).toList(), next(13, 10), "not all at the same time")
        assertEquals(emptyList(), next(14, 1001))
        assertEquals((16..23).toList(), next(15))
    }

    @Test
    fun `a program can start anywhere and go back`() {
        assertEquals(emptyList(), next(20))
        assertEquals((18 downTo 11).toList(), next(19))
        assertEquals(emptyList(), next(30), "it goes somewhere else")
        assertEquals((32..39).toList(), next(31))
        assertEquals(listOf(39, 38), next(40), "it can go back from the last one")
    }

    @Test
    fun `a program can use a file again before it goes on`() {
        next(10)
        assertEquals(emptyList(), next(10))
        next(11)
        assertEquals(emptyList(), next(11, 100))
        assertEquals((13..20).toList(), next(12))
    }

    /** With each step, it would seem to turn around, and to need what is there. */
    @Test
    fun `a program can go back and forth between two folders`() {
        next(20)
        next(21)
        repeat(3) { for (name in 20..21) assertEquals(emptyList(), next(name)) }
        assertEquals((23..30).toList(), next(22))
    }

    /** Only then can it need what is next to the folder that it has gone into. */
    @Test
    fun `it is known for a second what follows after a folder`() {
        walk.start()
        next(10)
        assertEquals(listOf("11", "12"), walk.after("10"))
        assertEquals(null, walk.after("11"))
        assertFalse(walk.goDeep("11"))
        assertTrue(walk.goDeep("10"))
        next(11)
        assertTrue(walk.isDeep, "it does the same in the next one")
        now += Duration.ofSeconds(1).toNanos()
        assertEquals(null, walk.after("11"))
        next(12, 1500)
        assertEquals(null, walk.after("12"), "it is slow")
        walk.start()
        assertFalse(walk.isDeep)
    }

    @Test
    fun `one step can be too little to know`() {
        val walk = Walk(first = 0) { now }
        assertEquals(emptyList(), walk.next("10", succession))
        assertEquals(listOf("12", "13"), walk.next("11", succession).take(2))
    }

    /** The order is not known while a new list arrives. */
    @Test
    fun `a step counts even if it is not known what comes next`() {
        next(10)
        assertEquals(emptyList(), next(11, succession = null))
        assertEquals((13..20).toList(), next(12))
    }
}
