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

/** The namespace of the types themselves, like `xs:boolean`. */
private const val XS = "http://www.w3.org/2001/XMLSchema"
/** The namespace of the attribute `xsi:type`, which gives an element its type. */
private const val XSI = "http://www.w3.org/2001/XMLSchema-instance"
/** The namespace of the property in the examples of RFC 4316. */
private const val Z = "http://ns.example.org/standards/z39.50"

/** The property in the examples of RFC 4316. */
private val released = QName(Z, "released")

/**
 * Datatypes for properties (RFC 4316), an experimental extension of PROPPATCH
 * ([section 4](https://www.rfc-editor.org/rfc/rfc4316.html#section-4)) and PROPFIND
 * ([section 5](https://www.rfc-editor.org/rfc/rfc4316.html#section-5)).
 *
 * A client can mark a value as a number, a date and so on. A server that understands the type confirms it, and returns
 * it with the property. The tests use the file and the property from the examples of the RFC.
 */
class DatatypeTest {
    /** Sets [properties] on the file with one PROPPATCH. All prefixes that the tests use are declared around them. */
    private suspend fun WebDavTestScope.set(properties: String): MultiStatus = proppatch(
        "/bar.html",
        """<D:propertyupdate xmlns:D="DAV:" xmlns:xsi="$XSI" xmlns:xs="$XS" xmlns:Z="$Z">
            <D:set><D:prop>$properties</D:prop></D:set></D:propertyupdate>""",
    )

    /** All properties of the file that a normal PROPFIND finds. */
    private suspend fun WebDavTestScope.properties(): Map<QName, Element> =
        propfind("/bar.html").properties("/bar.html")

    /** The type that `xsi:type` names, whatever prefix it uses. This is null if there is no such attribute. */
    private val Element.type: QName?
        get() = getAttributeNS(XSI, "type").ifEmpty { null }?.let {
            QName(lookupNamespaceURI(it.substringBefore(':')), it.substringAfter(':'))
        }

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc4316.html#section-4):
     *
     * > The server should indicate successful detection and parsing of the typed value by setting the xsi:type
     * > attribute on the property element in the response body
     *
     * This is the first example of the RFC, [section 4.1](https://www.rfc-editor.org/rfc/rfc4316.html#section-4.1). The
     * answer to PROPPATCH must have the property with its type, but without its value, as in any answer to PROPPATCH.
     * From this a client learns that the server knows about types, without asking in advance.
     */
    @Test
    fun `4_1 a type that was understood is confirmed`() = webDavTest {
        send("PUT", "/bar.html", "x")
        val result = set("<Z:released xsi:type='xs:boolean'>false</Z:released>")
        val property = result.properties("/bar.html").getValue(released)
        assertEquals(QName(XS, "boolean"), property.type)
        assertEquals("", property.textContent)
    }

    /**
     * [Section 4.2](https://www.rfc-editor.org/rfc/rfc4316.html#section-4.2):
     *
     * > the request failed because the supplied value "t" is not a valid representation for a boolean value.
     *
     * A boolean can be `true`, `false`, `1` or `0`, but not `t`. The property gets the status 422 of the example, and a
     * description with the name of the type, for the people who have to find the mistake.
     *
     * The test adds a second property that is right. PROPPATCH sets all or nothing, so it fails with 424, and its type
     * is not confirmed: that would look as if it had been stored.
     */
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

    /**
     * [Section 4.3](https://www.rfc-editor.org/rfc/rfc4316.html#section-4.3):
     *
     * > the request succeeded, but the server did not know how to handle the datatype "Z:custom". Therefore, no
     * > datatype information was returned in the response body.
     *
     * After the type of the example come others that lead nowhere: a name that does not exist in XML Schema, a prefix
     * that is not declared, a name without a prefix, and an empty one. None of them is a reason to refuse the property,
     * whose value must be stored as it is.
     */
    @Test
    fun `4_3 a type that is not known is not confirmed`() = webDavTest {
        send("PUT", "/bar.html", "x")
        for (type in listOf("Z:custom", "xs:custom", "undeclared:boolean", "boolean", "")) {
            val result = set("<Z:released xsi:type='$type'>t</Z:released>")
            assertNull(result.properties("/bar.html").getValue(released).type, type)
            assertEquals("t", properties().getValue(released).textContent, type)
        }
    }

    /**
     * [Section 5](https://www.rfc-editor.org/rfc/rfc4316.html#section-5):
     *
     * > PROPFIND is extended to return the datatype information for properties by adding "xsi:type" attributes to the
     * > property elements
     *
     * This is the example of [section 5.1](https://www.rfc-editor.org/rfc/rfc4316.html#section-5.1), once with the
     * names of the properties and once for all of them. The value `1` must come back as it was sent, not as `true`,
     * although both mean the same. The media type, which is a live property, must not have a type.
     */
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

    /**
     * [Section 5](https://www.rfc-editor.org/rfc/rfc4316.html#section-5):
     *
     * > The datatype MUST be different from "xs:string" (because this can be considered the default datatype).
     *
     * The list in this section says when a type is left out, but gives its two points the wrong way round, as
     * conditions for sending it. The meaning is clear from
     * [section 3](https://www.rfc-editor.org/rfc/rfc4316.html#section-3): "type information is not required for live
     * properties defined in WebDAV \[RFC2518\] and for properties of type "xs:string"."
     */
    @Test
    fun `5 PROPFIND leaves out the type of strings`() = webDavTest {
        send("PUT", "/bar.html", "x")
        set("<Z:released xsi:type='xs:string'>soon</Z:released>")
        val property = properties().getValue(released)
        assertNull(property.type)
        assertEquals("soon", property.textContent)
    }

    /**
     * [Section 5](https://www.rfc-editor.org/rfc/rfc4316.html#section-5):
     *
     * > The property's datatype MUST NOT be defined in \[RFC2518\] (because these types are already well-defined).
     *
     * The client sets two properties of WebDAV and gives them types. The values fit, so they are stored, but the types
     * do not come back.
     */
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
