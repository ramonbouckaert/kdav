package io.bouckaert.kdav.standards.rfc3253

import io.bouckaert.kdav.davName
import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What RFC 3253 says about all of its properties, for the three that say what a resource supports: its methods
 * ([section 3.1.3](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.1.3)), its live properties
 * ([section 3.1.4](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.1.4)) and its reports
 * ([section 3.1.5](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.1.5)).
 *
 * kdav has no versions, and so none of the other properties. It has these because RFC 3648, RFC 5995 and RFC 6578
 * require them. Their values are tested with those RFCs, and in [ReportTest].
 */
class SupportedPropertyTest {
    private val names = listOf("supported-method-set", "supported-live-property-set", "supported-report-set")

    /**
     * [Section 3.11](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.11):
     *
     * > A DAV:allprop PROPFIND request SHOULD NOT return any of the properties defined by this document.
     *
     * This is checked for a file and for a collection.
     */
    @Test
    fun `3_11 allprop leaves the properties out`() = webDavTest {
        send("PUT", "/a", "x")
        for (path in listOf("/a", "/")) {
            val found = propfind(path).properties(path).keys
            assertEquals(emptySet(), found intersect names.map { davName(it) }.toSet(), path)
        }
    }

    /**
     * [Section 3.12](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.12):
     *
     * > (DAV:cannot-modify-protected-property): An attempt to modify a property that is defined by this document, as
     * > being protected for that kind of resource, MUST fail.
     */
    @Test
    fun `3_12 the protected properties cannot be set`() = webDavTest {
        send("PUT", "/a", "x")
        for (name in names) {
            val body = "<propertyupdate xmlns='DAV:'><set><prop><$name>x</$name></prop></set></propertyupdate>"
            val result = proppatch("/a", body)
            assertEquals(davName("cannot-modify-protected-property"), result.condition("/a", 403), name)
        }
    }
}
