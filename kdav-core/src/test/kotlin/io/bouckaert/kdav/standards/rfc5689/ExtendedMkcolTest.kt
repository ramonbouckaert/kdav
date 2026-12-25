package io.bouckaert.kdav.standards.rfc5689

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.child
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.parseXml
import io.bouckaert.kdav.qName
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import javax.xml.namespace.QName
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** The type of an ordinary collection, which is the only one that kdav can create. */
private const val COLLECTION = "<D:resourcetype><D:collection/></D:resourcetype>"
/**
 * A type of collection that does not exist, from the example in
 * [section 3.5](https://www.rfc-editor.org/rfc/rfc5689.html#section-3.5).
 */
private const val SPECIAL = "<D:resourcetype><D:collection/><E:special-resource/></D:resourcetype>"
/** The other property from the example. */
private const val NAME = "<D:displayname>Special Resource</D:displayname>"

/**
 * MKCOL with a body (RFC 5689), which creates a collection and sets its properties in one step.
 *
 * It either succeeds as a whole or creates nothing. With MKCOL and PROPPATCH as two requests, a client could be
 * interrupted between them. MKCOL without a body is tested in `standards/rfc4918/MkcolTest`.
 */
class ExtendedMkcolTest {
    /** A `DAV:set` element for these [properties]. */
    private fun set(vararg properties: String) = "<D:set><D:prop>${properties.joinToString("")}</D:prop></D:set>"

    /** Creates a collection at [path], with this [content] in the `DAV:mkcol` element and this media [type]. */
    private suspend fun WebDavTestScope.mkcol(
        path: String,
        content: String,
        type: ContentType = ContentType.Application.Xml,
    ): HttpResponse {
        val body = "<D:mkcol xmlns:D='DAV:' xmlns:E='http://example.com/ns/'>$content</D:mkcol>"
        return send("MKCOL", path, body.toByteArray()) { contentType(type) }
    }

    /**
     * The status and precondition code of each property in a `DAV:mkcol-response`.
     *
     * [Section 3](https://www.rfc-editor.org/rfc/rfc5689.html#section-3):
     *
     * > an XML document containing a single DAV:mkcol-response XML element, which MUST contain DAV:propstat XML
     * > elements with the status of each property when the request fails
     */
    private suspend fun outcomes(response: HttpResponse): Map<QName, Pair<String, QName?>> {
        val root = parseXml(response.bodyAsBytes())
        assertEquals(davName("mkcol-response"), root.qName)
        return root.childElements.flatMap { propstat ->
            assertEquals(davName("propstat"), propstat.qName)
            val status = propstat.child(davName("status"))!!.textContent
            val condition = propstat.child(davName("error"))?.childElements?.single()?.qName
            propstat.child(davName("prop"))!!.childElements.map { it.qName to (status to condition) }
        }.toMap()
    }

    /**
     * [Section 3](https://www.rfc-editor.org/rfc/rfc5689.html#section-3):
     *
     * > One or more DAV:set XML elements may be included in the DAV:mkcol XML element to allow setting properties on
     * > the collection as it is created.
     *
     * [Section 3](https://www.rfc-editor.org/rfc/rfc5689.html#section-3):
     *
     * > When an empty response body is returned with a success request status code, the client can assume that all
     * > properties were set.
     *
     * There is a live property, a dead one with an attribute and an element in it, and the type. After the 201 with an
     * empty body, PROPFIND must find all of them as they were sent.
     */
    @Test
    fun `3 a collection is created with its properties`() = webDavTest {
        val response = mkcol("/c/", set(COLLECTION, NAME, "<E:p a='b'><E:q/></E:p>"))
        assertEquals(HttpStatusCode.Created, response.status)
        assertEquals("", response.bodyAsText()) // which means that every property was set
        val properties = propfind("/c/").properties("/c/")
        assertEquals("Special Resource", properties[davName("displayname")]?.textContent)
        assertEquals("b", properties[QName("http://example.com/ns/", "p")]?.getAttribute("a"))
        val types = properties[davName("resourcetype")]!!.childElements
        assertEquals(listOf(davName("collection")), types.map { it.qName })
    }

    /**
     * [Section 3](https://www.rfc-editor.org/rfc/rfc5689.html#section-3):
     *
     * > The Content-Type request header MUST be set appropriately for an XML body (e.g., set to "text/xml" or
     * > "application/xml").
     *
     * [Section 3](https://www.rfc-editor.org/rfc/rfc5689.html#section-3):
     *
     * > to create a collection of a particular type, the DAV:resourcetype XML element MUST be included
     *
     * An ordinary collection is not of a particular type, so its type can be left out. The URL has no slash at the end
     * here, which must work as with a normal MKCOL.
     */
    @Test
    fun `3 text_xml is accepted and resourcetype is optional`() = webDavTest {
        assertEquals(HttpStatusCode.Created, mkcol("/c", set(NAME), ContentType.Text.Xml).status)
        assertEquals("Special Resource", propfind("/c").value("/c/", "displayname"))
    }

    /**
     * [Section 3](https://www.rfc-editor.org/rfc/rfc5689.html#section-3):
     *
     * > servers MUST process any DAV:set instructions in document order (an exception to the normal rule that ordering
     * > is irrelevant).
     *
     * One property is set twice, so the order decides which value stays. It must be the second.
     */
    @Test
    fun `3 instructions are processed in document order`() = webDavTest {
        val second = "<D:displayname>second</D:displayname>"
        assertEquals(HttpStatusCode.Created, mkcol("/c", set(NAME) + set(second)).status)
        assertEquals("second", propfind("/c").value("/c/", "displayname"))
    }

    /**
     * [Section 3.3](https://www.rfc-editor.org/rfc/rfc5689.html#section-3.3):
     *
     * > (precondition) -- The server MUST support the specified resourcetype value for the specified collection.
     *
     * [Section 3](https://www.rfc-editor.org/rfc/rfc5689.html#section-3):
     *
     * > MUST specify the expected resource type elements for the new resource, which MUST include the DAV:collection
     * > element that needs to be present for any WebDAV collection.
     *
     * First comes the example of [section 3.5](https://www.rfc-editor.org/rfc/rfc5689.html#section-3.5), whose answer
     * must have the same statuses and the same condition code. In the other two cases the type leaves out
     * `DAV:collection`, so the new resource would not be a collection.
     *
     * The name is fine in all three, but fails with 424 because of the type. The collection must not exist afterwards:
     * a client that wanted, say, a calendar cannot use an ordinary folder.
     */
    @Test
    fun `3 and 3_3 an unsupported type creates nothing`() = webDavTest {
        // 3.5 has this example. The other types leave out the required DAV:collection.
        for (type in listOf(SPECIAL, "<D:resourcetype/>", "<D:resourcetype><E:special-resource/></D:resourcetype>")) {
            val response = mkcol("/c/", set(type, NAME))
            assertEquals(HttpStatusCode.Forbidden, response.status, type)
            val expected = mapOf(
                davName("resourcetype") to ("HTTP/1.1 403 Forbidden" to davName("valid-resourcetype")),
                davName("displayname") to ("HTTP/1.1 424 Failed Dependency" to null),
            )
            assertEquals(expected, outcomes(response), type)
            assertFalse(isMapped("/c/"), type)
        }
    }

    /**
     * [Section 3](https://www.rfc-editor.org/rfc/rfc5689.html#section-3):
     *
     * > If any one instruction fails to execute successfully, all instructions MUST fail (i.e., either all succeed or
     * > all fail). ... Failure to set a property value on the collection MUST result in a failure of the overall MKCOL
     * > request -- i.e., the collection is not created.
     *
     * The entity tag is made by the server and cannot be set. It comes last, in a `set` element of its own, after two
     * properties that are fine. A server that created the collection first and stopped at the error would leave it
     * behind.
     */
    @Test
    fun `3 a property that cannot be set creates nothing`() = webDavTest {
        val response = mkcol("/c", set(COLLECTION, NAME) + set("<D:getetag>x</D:getetag>"))
        assertEquals(HttpStatusCode.Forbidden, response.status)
        val outcomes = outcomes(response)
        assertEquals(davName("cannot-modify-protected-property"), outcomes[davName("getetag")]?.second)
        for (name in listOf("resourcetype", "displayname")) {
            assertEquals("HTTP/1.1 424 Failed Dependency", outcomes[davName(name)]?.first, name)
        }
        assertFalse(isMapped("/c"))
    }

    /**
     * [Section 3](https://www.rfc-editor.org/rfc/rfc5689.html#section-3):
     *
     * > if any error occurs during processing, all executed instructions MUST be undone and a proper error result
     * > returned.
     *
     * The value has 100,000 characters, which is more than the attributes of a file on ZFS can take. So this error only
     * appears when kdav tries to store it, after the request itself has been found to be in order. The collection must
     * not exist then either.
     */
    @Test
    fun `3 properties that do not fit create nothing`() = webDavTest {
        val response = mkcol("/c", set(NAME, "<E:p>${"x".repeat(100_000)}</E:p>"))
        assertEquals(HttpStatusCode.InsufficientStorage, response.status)
        assertEquals(2, outcomes(response).size)
        assertFalse(isMapped("/c"))
    }

    /**
     * [Section 3](https://www.rfc-editor.org/rfc/rfc5689.html#section-3):
     *
     * > XML-typed bodies for an MKCOL request that do not have DAV:mkcol as the root element are reserved for future
     * > usage.
     *
     * [RFC 4918 section 9.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.3):
     *
     * > If the server receives a MKCOL request entity type it does not support or understand, it MUST respond with a
     * > 415 (Unsupported Media Type) status code.
     *
     * One request has another root element, and one has the right content but says that it is plain text. The third has
     * the right type but XML that is cut off. It is a bad request and gets 400, because a client that sees 415 might
     * try again without the properties.
     */
    @Test
    fun `3 other root elements and other media types are not supported`() = webDavTest {
        val other = "<D:other xmlns:D='DAV:'/>".toByteArray()
        val unsupported = listOf(
            send("MKCOL", "/c", other) { contentType(ContentType.Application.Xml) },
            mkcol("/c", set(NAME), ContentType.Text.Plain),
        )
        for (response in unsupported) assertEquals(HttpStatusCode.UnsupportedMediaType, response.status)
        val malformed = send("MKCOL", "/c", "<D:mkcol".toByteArray()) { contentType(ContentType.Application.Xml) }
        assertEquals(HttpStatusCode.BadRequest, malformed.status)
        assertFalse(isMapped("/c"))
    }

    /**
     * [Section 3](https://www.rfc-editor.org/rfc/rfc5689.html#section-3):
     *
     * > In all other respects, the behavior of the extended MKCOL request follows that of the standard MKCOL request.
     *
     * These are the refusals of a normal MKCOL: something is at the URL already, a collection above it is missing, and
     * the collection above it is locked. They must have the same status codes when there is a body.
     */
    @Test
    fun `3 otherwise it behaves like MKCOL`() = webDavTest {
        send("PUT", "/a", "x")
        assertEquals(HttpStatusCode.MethodNotAllowed, mkcol("/a", set(NAME)).status)
        assertEquals(HttpStatusCode.MethodNotAllowed, mkcol("/", set(NAME)).status)
        assertEquals(HttpStatusCode.Conflict, mkcol("/missing/c", set(NAME)).status)
        lockToken("/", "Depth" to "0")
        assertEquals(HttpStatusCode.Locked, mkcol("/c", set(NAME)).status)
    }

    /**
     * [Section 3.1](https://www.rfc-editor.org/rfc/rfc5689.html#section-3.1):
     *
     * > A server supporting the features described in this document MUST include "extended-mkcol" as a field in the DAV
     * > response header from an OPTIONS request on any URI that supports use of the extended MKCOL method.
     *
     * MKCOL needs a URL where nothing exists, so such a URL is tried as well as the root.
     */
    @Test
    fun `3_1 OPTIONS advertises extended-mkcol`() = webDavTest {
        for (path in listOf("/", "/unmapped")) {
            assertContains(send("OPTIONS", path).headers["DAV"]!!.split(", "), "extended-mkcol", path)
        }
    }
}
