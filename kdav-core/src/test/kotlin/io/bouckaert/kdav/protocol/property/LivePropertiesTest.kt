package io.bouckaert.kdav.protocol.property

import io.bouckaert.kdav.dav
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class LivePropertiesTest {
    @Test
    fun `there is one property with each name`() {
        val property = StructuredProperty<Described>(dav("x")) { null }
        assertEquals(setOf(dav("x")), LiveProperties(listOf(property)).names)
        assertFailsWith<IllegalArgumentException> { LiveProperties(listOf(property, property)) }
    }
}
