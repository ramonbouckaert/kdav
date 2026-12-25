package io.bouckaert.kdav

import io.bouckaert.kdav.xml.XmlWriter
import io.bouckaert.kdav.xml.parseDocument
import org.xml.sax.SAXException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DavXmlTest {
    private fun rewritten(xml: String) =
        parseDocument(buildString { XmlWriter(this).copy(parseDocument(xml.toByteArray()).detached()) }.toByteArray())

    @Test
    fun `an element with very many attributes can be read back`() {
        val attributes = (1..1000).joinToString(" ") { "xmlns:n$it='urn:$it' n$it:a='$it'" }
        assertEquals(2000, rewritten("<a $attributes/>").attributes.length)
    }

    @Test
    fun `very deep nesting is refused`() {
        assertFailsWith<SAXException> { parseDocument(("<a>".repeat(5000) + "</a>".repeat(5000)).toByteArray()) }
    }

    @Test
    fun `XML 1_1 is refused`() {
        assertFailsWith<SAXException> { parseDocument("<?xml version='1.1'?><a>&#1;</a>".toByteArray()) }
    }
}
