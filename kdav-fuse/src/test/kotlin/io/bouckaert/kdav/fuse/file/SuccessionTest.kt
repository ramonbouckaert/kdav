package io.bouckaert.kdav.fuse.file

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SuccessionTest {
    private fun after(names: List<String>, last: String, name: String) = Succession(names).after(last, name)?.toList()
    private fun startingWith(names: List<String>, name: String) = Succession(names).startingWith(name).toList()

    @Test
    fun `a program can go through files as they are listed or in the order of the alphabet, and also back`() {
        val names = listOf("d", "a", "c", "b")
        assertEquals(listOf("c", "b"), after(names, "d", "a"))
        assertEquals(listOf("a", "d"), after(names, "b", "c"))
        assertEquals(listOf("c", "d"), after(names, "a", "b"))
        assertEquals(listOf("b", "a"), after(names, "d", "c"))
        assertNull(after(names, "b", "d"))
    }

    /** GNOME Files counts what is in the folders that it shows from the last one to the first. */
    @Test
    fun `file managers have an order of their own`() {
        val names = listOf("x 9", "B", "x 10", "a", "c")
        assertEquals(listOf("c", "x 9", "x 10"), after(names, "a", "B"))
        assertEquals(listOf("c", "B", "a"), after(names, "x 10", "x 9"), "in the alphabet, this would be the end")
        assertEquals(listOf("B", "a"), after(names, "x 9", "c"))
    }

    @Test
    fun `nothing comes after the last one`() {
        for (names in listOf(listOf("a", "b"), listOf("b", "x", "c", "a"))) {
            assertEquals(emptyList(), after(names, "b", "a"))
        }
    }

    /** This is what `*.txt` does. */
    @Test
    fun `one kind of file can be used alone`() {
        val names = listOf("1.txt", "2.jpg", "3.txt", "4.txt", "5.jpg", "6.txt", "7")
        assertEquals(listOf("4.txt", "6.txt"), after(names, "1.txt", "3.txt"))
        assertEquals(emptyList(), after(names, "2.jpg", "5.jpg"))
        assertEquals(listOf("3.txt", "4.txt", "5.jpg", "6.txt", "7"), after(names, "1.txt", "2.jpg"))
    }

    @Test
    fun `the first one is at either end of an order`() {
        val names = listOf("c", "a", "e", "b", "d")
        assertEquals(listOf("a", "e", "b", "d"), startingWith(names, "c"))
        assertEquals(listOf("b", "e", "a", "c"), startingWith(names, "d"))
        assertEquals(listOf("b", "c", "d", "e"), startingWith(names, "a"))
        assertEquals(emptyList(), startingWith(names, "b"))
        assertEquals(emptyList(), startingWith(listOf("a"), "a"))
    }

    @Test
    fun `nothing is known about a file that is not in the list`() {
        val names = listOf("a", "b")
        assertNull(after(names, "a", "c"))
        assertNull(after(names, "c", "a"))
        assertEquals(emptyList(), startingWith(names, "c"))
    }
}
