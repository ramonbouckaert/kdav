package io.bouckaert.kdav.protocol.property.value

import kotlin.test.Test
import kotlin.test.assertEquals

class CaseFoldingTest {
    @Test
    fun `letters are the same in either case`() {
        val same = listOf("ABC" to "abc", "É" to "é", "Straße" to "STRASSE", "ẞ" to "ß", "ΌΣΟΣ" to "όσος", "ﬁ" to "FI")
        for ((one, other) in same) assertEquals(one.foldCase(), other.foldCase(), "$one $other")
    }

    @Test
    fun `the Turkic letters are not taken for the others`() {
        assertEquals("i\u0307", "\u0130".foldCase()) // a capital I with a dot
        assertEquals("\u0131", "\u0131".foldCase()) // a small one without
    }
}
