package io.bouckaert.kdav.xml

import io.bouckaert.kdav.detached
import org.xml.sax.SAXException
import javax.xml.XMLConstants.XML_NS_URI
import javax.xml.namespace.QName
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
    fun `attributes and namespaces are read back as they were written`() {
        val value = "<a href=\"x\">'&amp;'\r\n\t]]> é 🎄"
        val attributes = mapOf("xml:lang" to "en", "xmlns:n" to "urn:$value", "n:a" to value, "b" to value)
        for (name in listOf(dav("a"), QName("a"), QName("urn:$value", "a"))) {
            val writes = listOf<Write>(
                { element(name, attributes) },
                { element(name, value, attributes) },
                { element(name, attributes) { text(value) } },
            )
            for ((i, write) in writes.withIndex()) {
                val element = write.toElement()
                assertEquals(name, element.qName)
                assertEquals(if (i == 0) "" else value, element.textContent)
                assertEquals("en", element.getAttributeNS(XML_NS_URI, "lang"))
                assertEquals(value, element.getAttributeNS("urn:$value", "a"))
                assertEquals(value, element.getAttribute("b"))
            }
        }
    }

    @Test
    fun `very deep nesting is refused`() {
        assertFailsWith<SAXException> { parseDocument(("<a>".repeat(5000) + "</a>".repeat(5000)).toByteArray()) }
    }

    @Test
    fun `XML 1_1 is refused`() {
        assertFailsWith<SAXException> { parseDocument("<?xml version='1.1'?><a>&#1;</a>".toByteArray()) }
    }

    @Test
    fun `characters that XML cannot have are left out`() {
        val text = buildString { XmlWriter(this).text("a\u0000\u0001\u000B\u001Fb\uFFFE\uFFFFc\uFFFD") }
        assertEquals("abc\uFFFD", text)
    }
}
