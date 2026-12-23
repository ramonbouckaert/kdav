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

private const val COLLECTION = "<D:resourcetype><D:collection/></D:resourcetype>"
private const val SPECIAL = "<D:resourcetype><D:collection/><E:special-resource/></D:resourcetype>"
private const val NAME = "<D:displayname>Special Resource</D:displayname>"

class ExtendedMkcolTest {
    private fun set(vararg properties: String) = "<D:set><D:prop>${properties.joinToString("")}</D:prop></D:set>"

    private suspend fun WebDavTestScope.mkcol(
        path: String,
        content: String,
        type: ContentType = ContentType.Application.Xml,
    ): HttpResponse {
        val body = "<D:mkcol xmlns:D='DAV:' xmlns:E='http://example.com/ns/'>$content</D:mkcol>"
        return send("MKCOL", path, body.toByteArray()) { contentType(type) }
    }

    /** The status and precondition code of each property in a `DAV:mkcol-response`. */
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

    @Test
    fun `3 text_xml is accepted and resourcetype is optional`() = webDavTest {
        assertEquals(HttpStatusCode.Created, mkcol("/c", set(NAME), ContentType.Text.Xml).status)
        assertEquals("Special Resource", propfind("/c").value("/c/", "displayname"))
    }

    @Test
    fun `3 instructions are processed in document order`() = webDavTest {
        val second = "<D:displayname>second</D:displayname>"
        assertEquals(HttpStatusCode.Created, mkcol("/c", set(NAME) + set(second)).status)
        assertEquals("second", propfind("/c").value("/c/", "displayname"))
    }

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

    @Test
    fun `3 properties that do not fit create nothing`() = webDavTest {
        val response = mkcol("/c", set(NAME, "<E:p>${"x".repeat(100_000)}</E:p>"))
        assertEquals(HttpStatusCode.InsufficientStorage, response.status)
        assertEquals(2, outcomes(response).size)
        assertFalse(isMapped("/c"))
    }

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

    @Test
    fun `3 otherwise it behaves like MKCOL`() = webDavTest {
        send("PUT", "/a", "x")
        assertEquals(HttpStatusCode.MethodNotAllowed, mkcol("/a", set(NAME)).status)
        assertEquals(HttpStatusCode.MethodNotAllowed, mkcol("/", set(NAME)).status)
        assertEquals(HttpStatusCode.Conflict, mkcol("/missing/c", set(NAME)).status)
        lockToken("/", "Depth" to "0")
        assertEquals(HttpStatusCode.Locked, mkcol("/c", set(NAME)).status)
    }

    @Test
    fun `3_1 OPTIONS advertises extended-mkcol`() = webDavTest {
        for (path in listOf("/", "/unmapped")) {
            assertContains(send("OPTIONS", path).headers["DAV"]!!.split(", "), "extended-mkcol", path)
        }
    }
}
