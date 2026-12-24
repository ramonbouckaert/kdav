package io.bouckaert.kdav.standards.rfc4316

import io.bouckaert.kdav.MultiStatus
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.webDavTest
import org.w3c.dom.Element
import javax.xml.namespace.QName
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull

private const val XS = "http://www.w3.org/2001/XMLSchema"
private const val XSI = "http://www.w3.org/2001/XMLSchema-instance"
private const val Z = "http://ns.example.org/standards/z39.50"

private val released = QName(Z, "released")

class DatatypeTest {
    private suspend fun WebDavTestScope.set(properties: String): MultiStatus = proppatch(
        "/bar.html",
        """<D:propertyupdate xmlns:D="DAV:" xmlns:xsi="$XSI" xmlns:xs="$XS" xmlns:Z="$Z">
            <D:set><D:prop>$properties</D:prop></D:set></D:propertyupdate>""",
    )

    private suspend fun WebDavTestScope.properties(): Map<QName, Element> =
        propfind("/bar.html").properties("/bar.html")

    /** The type that `xsi:type` names, whatever prefix it uses. */
    private val Element.type: QName?
        get() = getAttributeNS(XSI, "type").ifEmpty { null }?.let {
            QName(lookupNamespaceURI(it.substringBefore(':')), it.substringAfter(':'))
        }

    @Test
    fun `4_1 a type that was understood is confirmed`() = webDavTest {
        send("PUT", "/bar.html", "x")
        val result = set("<Z:released xsi:type='xs:boolean'>false</Z:released>")
        val property = result.properties("/bar.html").getValue(released)
        assertEquals(QName(XS, "boolean"), property.type)
        assertEquals("", property.textContent)
    }

    @Test
    fun `4_2 a value that does not fit its type is refused`() = webDavTest {
        send("PUT", "/bar.html", "x")
        val result = set("<Z:released xsi:type='xs:boolean'>t</Z:released><Z:other xsi:type='xs:int'>1</Z:other>")
        assertEquals(setOf(released), result.properties("/bar.html", 422).keys)
        assertContains(result.description("/bar.html", 422)!!, "xs:boolean")
        // Nothing was set, so no type is confirmed either.
        assertNull(result.properties("/bar.html", 424).getValue(QName(Z, "other")).type)
        assertEquals(emptySet(), properties().keys.filter { it.namespaceURI == Z }.toSet())
    }

    @Test
    fun `4_3 a type that is not known is not confirmed`() = webDavTest {
        send("PUT", "/bar.html", "x")
        for (type in listOf("Z:custom", "xs:custom", "undeclared:boolean", "boolean", "")) {
            val result = set("<Z:released xsi:type='$type'>t</Z:released>")
            assertNull(result.properties("/bar.html").getValue(released).type, type)
            assertEquals("t", properties().getValue(released).textContent, type)
        }
    }

    @Test
    fun `5_1 PROPFIND returns the type`() = webDavTest {
        send("PUT", "/bar.html", "x")
        set("<Z:released xsi:type='xs:boolean'>1</Z:released>")
        val named = propfind(
            "/bar.html",
            body = "<propfind xmlns='DAV:' xmlns:Z='$Z'><prop><getcontenttype/><Z:released/></prop></propfind>",
        ).properties("/bar.html")
        for (properties in listOf(named, properties())) {
            assertEquals(QName(XS, "boolean"), properties.getValue(released).type)
            assertEquals("1", properties.getValue(released).textContent)
            assertNull(properties.getValue(davName("getcontenttype")).type)
        }
    }

    @Test
    fun `5 PROPFIND leaves out the type of strings`() = webDavTest {
        send("PUT", "/bar.html", "x")
        set("<Z:released xsi:type='xs:string'>soon</Z:released>")
        val property = properties().getValue(released)
        assertNull(property.type)
        assertEquals("soon", property.textContent)
    }

    @Test
    fun `5 PROPFIND leaves out the types of properties that WebDAV defines`() = webDavTest {
        send("PUT", "/bar.html", "x")
        set(
            "<D:displayname xsi:type='xs:int'>5</D:displayname>" +
                "<D:getcontentlanguage xsi:type='xs:language'>en-AU</D:getcontentlanguage>",
        )
        val properties = properties()
        for ((name, value) in listOf("displayname" to "5", "getcontentlanguage" to "en-AU")) {
            assertNull(properties.getValue(davName(name)).type)
            assertEquals(value, properties.getValue(davName(name)).textContent)
        }
    }
}
