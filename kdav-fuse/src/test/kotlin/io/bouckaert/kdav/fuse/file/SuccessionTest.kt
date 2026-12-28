package io.bouckaert.kdav.fuse.file

import kotlin.test.Test
import kotlin.test.assertEquals

class SuccessionTest {
    private fun assertAfter(expected: List<String>, names: List<String>, vararg used: String) {
        val succession = Succession(names)
        val last = used.map { succession.after(it) }.last()
        assertEquals(expected, last)
    }

    @Test
    fun `whatever comes after two that are next to each other`() {
        val names = listOf("d", "a", "c", "b")
        assertAfter(listOf("c", "b"), names, "d", "a")
        assertAfter(listOf("c", "d"), names, "a", "b")
        assertAfter(listOf("b"), names, "d", "a", "c")
        assertAfter(emptyList(), names, "c", "b")
    }

    @Test
    fun `one kind of file can be read alone`() {
        val names = listOf("1.txt", "2.jpg", "3.txt", "4.txt", "5.jpg", "6.txt")
        assertAfter(listOf("4.txt", "6.txt"), names, "1.txt", "3.txt")
        assertAfter(listOf("3.txt", "4.txt", "5.jpg", "6.txt"), names, "1.txt", "2.jpg")
    }

    @Test
    fun `the first one can be enough`() {
        val names = listOf("b", "a", "c")
        assertEquals(listOf("a", "c"), Succession(names, startsWithFirst = true).after("b"))
        assertEquals(listOf("b", "c"), Succession(names, startsWithFirst = true).after("a"))
        assertEquals(emptyList(), Succession(names, startsWithFirst = true).after("c"))
        val succession = Succession(names, startsWithFirst = true)
        assertEquals(listOf(emptyList(), emptyList()), listOf("c", "b").map(succession::after))
        assertEquals(listOf("c"), succession.after("a"))
    }

    @Test
    fun `nothing is known about what is not in order`() {
        val names = listOf("a", "b", "c", "d")
        assertAfter(emptyList(), names, "a")
        assertAfter(emptyList(), names, "a", "c")
        assertAfter(emptyList(), names, "b", "a")
        assertAfter(emptyList(), names, "a", "a")
        assertAfter(emptyList(), names, "a", "new")
        assertAfter(listOf("c", "d"), names, "d", "a", "b")
    }
}
