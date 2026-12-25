package io.bouckaert.kdav

import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.protocol.property.datatype.datatype
import io.bouckaert.kdav.protocol.property.datatype.fitsDatatype
import io.bouckaert.kdav.protocol.property.update.parseMkcol
import io.bouckaert.kdav.protocol.property.update.parseProppatch
import io.bouckaert.kdav.xml.attributeList
import io.bouckaert.kdav.xml.isContentLanguage
import io.bouckaert.kdav.xml.parseDocument
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val NAMESPACES = "xmlns:xs='http://www.w3.org/2001/XMLSchema' " +
    "xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' xmlns:other='urn:other'"

class PropertyUpdateTest {
    private fun property(type: String, content: String, attributes: String = "") =
        parseDocument("<p $NAMESPACES xsi:type='$type' $attributes>$content</p>".toByteArray())

    /** A value that each type allows, and one that it does not if there is any. */
    private val examples = mapOf(
        "string" to ("any thing" to null),
        "boolean" to ("true" to "yes"),
        "decimal" to ("-1.50" to "1e3"),
        "float" to ("1e3" to "x"),
        "double" to ("INF" to "infinity"),
        "duration" to ("P1DT2H" to "1 day"),
        "dateTime" to ("2026-12-24T10:00:00Z" to "2026-02-30T10:00:00Z"),
        "time" to ("10:00:00" to "10:00"),
        "date" to ("2026-12-24" to "24/12/2026"),
        "gYearMonth" to ("2026-12" to "2026-13"),
        "gYear" to ("2026" to "26"),
        "gMonthDay" to ("--12-24" to "12-24"),
        "gDay" to ("---24" to "24"),
        "gMonth" to ("--12" to "12"),
        "hexBinary" to ("0aFF" to "0"),
        "base64Binary" to ("eA==" to "e"),
        "anyURI" to ("http://example.com/a" to "%zz:::"),
        "QName" to ("other:a" to "undeclared:a"),
        "normalizedString" to ("any thing" to null),
        "token" to ("any thing" to null),
        "language" to ("en-AU" to "en_AU"),
        "NMTOKEN" to ("1-a" to "a b"),
        "NMTOKENS" to ("a b" to "a,b"),
        "Name" to ("a:b" to "1"),
        "NCName" to ("a" to "a:b"),
        "integer" to ("-5" to "5.0"),
        "nonPositiveInteger" to ("0" to "1"),
        "negativeInteger" to ("-1" to "0"),
        "long" to ("9223372036854775807" to "9223372036854775808"),
        "int" to ("2147483647" to "2147483648"),
        "short" to ("32767" to "32768"),
        "byte" to ("-128" to "128"),
        "nonNegativeInteger" to ("0" to "-1"),
        "unsignedLong" to ("18446744073709551615" to "18446744073709551616"),
        "unsignedInt" to ("4294967295" to "4294967296"),
        "unsignedShort" to ("65535" to "65536"),
        "unsignedByte" to ("255" to "256"),
        "positiveInteger" to ("1" to "0"),
    )

    @Test
    fun `values are checked against every type`() {
        for ((type, values) in examples) {
            val (good, bad) = values
            assertEquals(type, property("xs:$type", good).datatype)
            assertTrue(property("xs:$type", good).fitsDatatype(), "$type $good")
            if (bad != null) assertFalse(property("xs:$type", bad).fitsDatatype(), "$type $bad")
            assertFalse(property("xs:$type", "<a/>").fitsDatatype(), "$type with an element")
        }
    }

    @Test
    fun `types that need a whole document are not checked`() {
        for (type in listOf("ID", "IDREF", "IDREFS", "ENTITY", "ENTITIES", "NOTATION", "anyType", "anySimpleType")) {
            assertNull(property("xs:$type", "a").datatype, type)
        }
    }

    @Test
    fun `the prefix of a type can be anything`() {
        val schema = "http://www.w3.org/2001/XMLSchema"
        assertEquals("int", property("q:int", "1", "xmlns:q='$schema'").datatype)
        assertEquals("int", property(" int ", "1", "xmlns='$schema'").datatype)
        assertNull(property("int", "1").datatype)
        assertNull(property("other:int", "1").datatype)
    }

    @Test
    fun `other attributes do not matter to a type`() {
        val attributes = listOf("xml:lang='en'", "a='b'", "other:a='b'", "xsi:nil='true'", "xsi:schemaLocation='a b'")
        for (attribute in attributes) {
            val value = property("xs:int", "1", attribute)
            assertTrue(value.fitsDatatype(), attribute)
            assertEquals(5, value.attributeList.size, "$attribute was removed")
            assertFalse(property("xs:int", "x", attribute).fitsDatatype(), attribute)
        }
    }

    @Test
    fun `a value too long to store is not checked`() {
        assertEquals("language", property("xs:language", "a" + "-a".repeat(16_000)).datatype)
        assertNull(property("xs:language", "a" + "-a".repeat(500_000)).datatype)
    }

    private fun changes(root: String, namespaces: Int, properties: Int): ByteArray {
        val declarations = (1..namespaces).joinToString(" ") { "xmlns:n$it='u'" }
        val content = "<D:set><D:prop>${"<p/>".repeat(properties)}</D:prop></D:set>"
        return "<D:$root xmlns:D='DAV:' $declarations>$content</D:$root>".toByteArray()
    }

    @Test
    fun `many namespaces and many properties are refused together, but not separately`() {
        for ((root, parse) in listOf("propertyupdate" to ::parseProppatch, "mkcol" to ::parseMkcol)) {
            assertEquals(1, parse(changes(root, 50_000, 1)).size)
            assertEquals(50_000, parse(changes(root, 0, 50_000)).size)
            assertEquals(1000, parse(changes(root, 50, 1000)).size)
            val e = assertFailsWith<DavException> { parse(changes(root, 1000, 1000)) }
            assertEquals(HttpStatusCode.InsufficientStorage, e.status)
        }
    }

    @Test
    fun `a content language can be a long list`() {
        val long = listOf(",en", "-en").map { "en" + it.repeat(300_000) }
        for (value in listOf("en", "en-AU, mi", "en-AU\t,mi") + long) {
            assertTrue(isContentLanguage(value), value.take(20))
            assertFalse(isContentLanguage("$value,"), value.take(20))
        }
        for (value in listOf("", "-", "en-", "en,,mi", "en\r\nmi", "toolongtobeone")) {
            assertFalse(isContentLanguage(value), value)
        }
    }
}
