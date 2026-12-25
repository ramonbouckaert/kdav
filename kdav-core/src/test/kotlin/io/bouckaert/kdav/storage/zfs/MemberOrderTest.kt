package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.storage.Position
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MemberOrderTest {
    /** Compares it with a plain list, which is slower but obviously right. */
    @Test
    fun `any changes give the same result as in a list`() {
        val random = Random(1)
        repeat(300) {
            val expected = ('a'..'e').map { "$it" }.take(random.nextInt(6)).toMutableList()
            val order = MemberOrder(expected)
            repeat(30) {
                val (name, other) = List(2) { ('a' + random.nextInt(7)).toString() }
                val positions = listOf(Position.First, Position.Last, Position.Before(other), Position.After(other))
                val position = positions.random(random)
                val isRelative = position in positions.drop(2)
                val isPossible = !isRelative || (other in expected && other != name)
                assertEquals(isPossible, order.place(name, position), "$name $position in $expected")
                if (isPossible) {
                    expected.remove(name)
                    when (position) {
                        Position.First -> expected.add(0, name)
                        Position.Last -> expected.add(name)
                        is Position.Before -> expected.add(expected.indexOf(other), name)
                        is Position.After -> expected.add(expected.indexOf(other) + 1, name)
                    }
                }
                assertEquals(expected, order.names, "$name $position")
                assertEquals(name in expected, name in order)
            }
        }
    }

    @Test
    fun `a new name takes the place of the old one, unless it has its own`() {
        assertEquals(listOf("a", "x", "c"), MemberOrder(listOf("a", "b", "c")).apply { rename("b", "x") }.names)
        assertEquals(listOf("b", "c"), MemberOrder(listOf("a", "b", "c")).apply { rename("a", "c") }.names)
    }

    @Test
    fun `any name can be recorded`() {
        val names = listOf("a", "%", "100%25", "two\nlines", "é 漢字 🎄", " ", "\r")
        val order = parseOrderAttribute(orderAttribute("DAV:custom", names))!!
        assertEquals("DAV:custom", order.type)
        assertEquals(names, order.names())
        assertEquals(emptyList(), parseOrderAttribute(orderAttribute("DAV:custom", emptyList()))!!.names())
    }

    @Test
    fun `an attribute can be written by hand, but nonsense is ignored`() {
        assertEquals(listOf("b", "a"), parseOrderAttribute("urn:x\nb\n\na\n".toByteArray())!!.names())
        assertEquals(listOf("a"), parseOrderAttribute("urn:x\n%zz\na".toByteArray())!!.names())
        for (content in listOf("", "\n", "a\nb", "DAV:unordered\na")) {
            assertNull(parseOrderAttribute(content.toByteArray()), content)
        }
    }

    @Test
    fun `very many changes to very many members are quick`() {
        val order = MemberOrder((1..200_000).map { "$it" })
        for (i in 1..200_000) assertTrue(order.place("$i", Position.Before("${200_001 - i}")) || i == 200_001 - i)
        assertFalse(order.place("1", Position.After("missing")))
        assertEquals(200_000, order.names.toSet().size)
    }
}
