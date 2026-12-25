package io.bouckaert.kdav.standards.rfc8144

import io.bouckaert.kdav.WebDavTestScope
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
import kotlin.test.assertNull

private const val PROPFIND = "<propfind xmlns='DAV:'><prop><resourcetype/><foobar xmlns='urn:x'/></prop></propfind>"
private const val MINIMAL = "return=minimal"
private const val REPRESENTATION = "return=representation"
private val foobar = QName("urn:x", "foobar")

class PreferTest {
    private suspend fun WebDavTestScope.send(
        method: String,
        path: String,
        body: String?,
        vararg headers: Pair<String, String>,
    ) = send(method, path, body?.toByteArray()) {
        for ((name, value) in headers) this.headers.append(name, value)
    }

    private val HttpResponse.applied: String? get() = headers["Preference-Applied"]

    private fun update(property: String) =
        "<propertyupdate xmlns='DAV:'><set><prop>$property<x/></prop></set></propertyupdate>"

    @Test
    fun `2_1 a minimal PROPFIND leaves out missing properties`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        val full = send("PROPFIND", "/c/", PROPFIND, "Depth" to "1")
        assertNull(full.applied)
        val minimal = send("PROPFIND", "/c/", PROPFIND, "Depth" to "1", "Prefer" to MINIMAL)
        assertEquals(MINIMAL, minimal.applied)
        for ((response, missing) in listOf(full to setOf(foobar), minimal to emptySet())) {
            val result = multiStatus(response)
            for (href in listOf("/c/", "/c/a")) {
                assertEquals(setOf(davName("resourcetype")), result.properties(href).keys)
                assertEquals(missing, result.properties(href, 404).keys)
            }
        }
    }

    @Test
    fun `2_1 a minimal REPORT leaves out missing properties`() = webDavTest {
        val wanted = "<property name='resourcetype'/><property name='foobar' namespace='urn:x'/>"
        val nested = "<property name='principal-collection-set'>$wanted</property>"
        val body = "<expand-property xmlns='DAV:'>$wanted$nested</expand-property>"
        val full = send("REPORT", "/", body)
        assertNull(full.applied)
        val minimal = send("REPORT", "/", body, "Prefer" to MINIMAL)
        assertEquals(MINIMAL, minimal.applied)
        for (response in listOf(full, minimal)) assertContains(response.headers["Vary"].orEmpty(), "Prefer")
        assertEquals(3, Regex("foobar").findAll(full.bodyAsText()).count())
        assertEquals(setOf(foobar), multiStatus(full).properties("/", 404).keys)
        assertEquals(0, Regex("foobar| 404 ").findAll(minimal.bodyAsText()).count())
        assertEquals(2, multiStatus(minimal).properties("/").size)
    }

    @Test
    fun `2_1 a minimal PROPFIND that finds nothing still has a propstat`() = webDavTest {
        val body = "<propfind xmlns='DAV:'><prop><foobar xmlns='urn:x'/></prop></propfind>"
        val response = send("PROPFIND", "/", body, "Depth" to "0", "Prefer" to MINIMAL)
        assertEquals(HttpStatusCode.MultiStatus, response.status)
        val content = parseXml(response.bodyAsBytes()).childElements.single().childElements
        assertEquals(listOf(davName("href"), davName("propstat")), content.map { it.qName })
        val (prop, status) = content.last().childElements
        assertEquals(davName("prop"), prop.qName)
        assertEquals(0, prop.childNodes.length)
        assertEquals("HTTP/1.1 200 OK", status.textContent)
    }

    @Test
    fun `2_2 a minimal PROPPATCH has no body if it succeeds`() = webDavTest {
        val body = update("<displayname>My Container</displayname>")
        val response = send("PROPPATCH", "/", body, "Prefer" to MINIMAL)
        assertContains(listOf(HttpStatusCode.NoContent, HttpStatusCode.OK), response.status)
        assertEquals("", response.bodyAsText())
        assertEquals(MINIMAL, response.applied)
        assertEquals("My Container", propfind("/").value("/", "displayname"))
    }

    @Test
    fun `2_2 a minimal PROPPATCH that fails is reported in full`() = webDavTest {
        val response = send("PROPPATCH", "/", update("<getetag>x</getetag>"), "Prefer" to MINIMAL)
        assertNull(response.applied)
        val result = multiStatus(response)
        assertEquals(setOf(davName("getetag")), result.properties("/", 403).keys)
        assertEquals(setOf(davName("x")), result.properties("/", 424).keys)
    }

    @Test
    fun `2_3 a minimal extended MKCOL has no body if it succeeds`() = webDavTest {
        suspend fun mkcol(path: String, property: String) = send(
            "MKCOL", path, "<mkcol xmlns='DAV:'><set><prop>$property</prop></set></mkcol>".toByteArray(),
        ) {
            contentType(ContentType.Application.Xml)
            headers["Prefer"] = MINIMAL
        }
        val created = mkcol("/c", "<displayname>My Container</displayname>")
        assertEquals(HttpStatusCode.Created, created.status)
        assertEquals("", created.bodyAsText())
        assertEquals(MINIMAL, created.applied)
        val refused = mkcol("/d", "<getetag>x</getetag>")
        assertEquals(davName("mkcol-response"), parseXml(refused.bodyAsBytes()).qName)
        assertNull(refused.applied)
    }

    /** Checks that [response] has everything that a GET of [path] would. */
    private suspend fun WebDavTestScope.assertRepresents(path: String, response: HttpResponse) {
        val expected = send("GET", path)
        assertEquals(expected.bodyAsText(), response.bodyAsText())
        for (name in listOf("ETag", "Last-Modified", "Content-Type", "Content-Length", "Content-Language")) {
            assertEquals(expected.headers[name], response.headers[name], name)
        }
        assertEquals(path, response.headers["Content-Location"])
        assertEquals(REPRESENTATION, response.applied)
    }

    @Test
    fun `3_1 PUT returns the new representation`() = webDavTest {
        for ((content, status) in listOf("one" to HttpStatusCode.Created, "two" to HttpStatusCode.OK)) {
            val type = "Content-Type" to "text/x-test"
            val response = send("PUT", "/a", content, type, "Content-Language" to "en", "Prefer" to REPRESENTATION)
            assertEquals(status, response.status)
            assertEquals(content, response.bodyAsText())
            assertRepresents("/a", response)
        }
    }

    @Test
    fun `3_1 POST returns the new representation`() = webDavTest {
        val response = send("POST", "/", "x", "Prefer" to REPRESENTATION, "Content-Type" to "text/x-test")
        assertEquals(HttpStatusCode.Created, response.status)
        assertEquals("x", response.bodyAsText())
        assertRepresents(response.headers["Location"]!!, response)
    }

    @Test
    fun `3_1 COPY and MOVE return the representation of the destination`() = webDavTest {
        for (method in listOf("COPY", "MOVE")) {
            for (status in listOf(HttpStatusCode.Created, HttpStatusCode.OK)) {
                send("PUT", "/a", "x")
                val response = transfer(method, "/a", "/$method", "Prefer" to REPRESENTATION)
                assertEquals(status, response.status, method)
                assertRepresents("/$method", response)
            }
        }
    }

    @Test
    fun `3_2 a failed condition returns the current representation`() = webDavTest {
        send("PUT", "/a", "current")
        val conditions = listOf("If-Match" to "\"other\"", "If-None-Match" to "*", "If" to "([\"other\"])")
        for (method in listOf("PUT", "DELETE", "PROPPATCH", "COPY", "MOVE")) {
            for (condition in conditions) {
                val body = if (method == "PROPPATCH") update("") else "new"
                val headers = arrayOf(condition, "Destination" to "/b", "Prefer" to REPRESENTATION)
                val response = send(method, "/a", body, *headers)
                assertEquals(HttpStatusCode.PreconditionFailed, response.status, "$method $condition")
                assertEquals("current", response.bodyAsText(), "$method $condition")
                assertRepresents("/a", response)
            }
        }
    }

    @Test
    fun `3_2 a failed condition on an unmapped URL has nothing to return`() = webDavTest {
        val response = send("PUT", "/a", "x", "If-Match" to "*", "Prefer" to REPRESENTATION)
        assertEquals(HttpStatusCode.PreconditionFailed, response.status)
        assertEquals("", response.bodyAsText())
        assertNull(response.applied)
    }

    @Test
    fun `4 depth-noroot leaves out the target`() = webDavTest {
        send("MKCOL", "/c")
        send("MKCOL", "/c/d")
        send("PUT", "/c/d/a", "x")
        val all = listOf("/c/d/", "/c/d/a")
        val expected = mapOf("1" to listOf("/c/d/"), "infinity" to all, null to all)
        for ((depth, hrefs) in expected) {
            val headers = listOfNotNull(depth).map { "Depth" to it } + ("Prefer" to "depth-noroot")
            val response = send("PROPFIND", "/c/", PROPFIND, *headers.toTypedArray())
            assertEquals(hrefs, multiStatus(response).hrefs, "$depth")
            assertEquals("depth-noroot", response.applied)
        }
    }

    @Test
    fun `4 depth-noroot does not apply to Depth 0`() = webDavTest {
        val response = send("PROPFIND", "/", PROPFIND, "Depth" to "0", "Prefer" to "depth-noroot")
        assertEquals(listOf("/"), multiStatus(response).hrefs)
        assertNull(response.applied)
    }

    @Test
    fun `4 depth-noroot works together with return=minimal`() = webDavTest {
        send("PUT", "/a", "x")
        val separate = arrayOf("Prefer" to MINIMAL, "Prefer" to "depth-noroot")
        for (headers in listOf(arrayOf("Prefer" to "$MINIMAL, depth-noroot"), separate)) {
            val response = send("PROPFIND", "/", PROPFIND, "Depth" to "1", *headers)
            assertEquals("return=minimal, depth-noroot", response.applied)
            val result = multiStatus(response)
            assertEquals(listOf("/a"), result.hrefs)
            assertEquals(emptyMap(), result.properties("/a", 404))
        }
    }

    @Test
    fun `RFC 7240 2 how the header is read`() = webDavTest {
        val expected = mapOf(
            "RETURN = \"minimal\"; foo=\"some, parameter\"" to MINIMAL,
            "x, y=1;z, , return=minimal" to MINIMAL,
            "return=minimal, return=representation" to MINIMAL, // only the first counts
            "return=Minimal" to null, // values are case sensitive
            "x=\"a\\\", return=minimal\"" to null, // inside a quoted string
            "return" to null,
            "respond-async, wait=100" to null,
            "=;,\"" to null,
            "" to null,
        )
        for ((header, applied) in expected) {
            val response = send("PROPFIND", "/", PROPFIND, "Depth" to "0", "Prefer" to header)
            assertEquals(HttpStatusCode.MultiStatus, response.status, header)
            assertEquals(applied, response.applied, header)
        }
    }

    @Test
    fun `RFC 7240 2 PROPFIND varies by Prefer whether or not it is used`() = webDavTest {
        for (headers in listOf(emptyArray(), arrayOf("Prefer" to MINIMAL))) {
            assertEquals("Prefer", send("PROPFIND", "/", PROPFIND, "Depth" to "0", *headers).headers["Vary"])
        }
    }
}
