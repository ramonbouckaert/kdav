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

/** Asks for one property that everything has, and for one that nothing has. */
private const val PROPFIND = "<propfind xmlns='DAV:'><prop><resourcetype/><foobar xmlns='urn:x'/></prop></propfind>"
/** The preference for short answers ([section 2](https://www.rfc-editor.org/rfc/rfc8144.html#section-2)). */
private const val MINIMAL = "return=minimal"
/**
 * The preference for answers with the content of the resource
 * ([section 3](https://www.rfc-editor.org/rfc/rfc8144.html#section-3)).
 */
private const val REPRESENTATION = "return=representation"
/** The property that nothing has. */
private val foobar = QName("urn:x", "foobar")

/**
 * The `Prefer` header with WebDAV (RFC 8144). A client can ask for shorter answers, for answers that save it another
 * request, or for a listing without the collection itself.
 *
 * `Prefer` comes from RFC 7240. It is a wish and not a condition: a server that does not know it answers as usual. So
 * most tests also look at `Preference-Applied`, by which the server says what it has done.
 */
class PreferTest {
    /** Sends a request with these [headers], in which one name can occur several times. */
    private suspend fun WebDavTestScope.send(
        method: String,
        path: String,
        body: String?,
        vararg headers: Pair<String, String>,
    ) = send(method, path, body?.toByteArray()) {
        for ((name, value) in headers) this.headers.append(name, value)
    }

    /** The preferences that the server says it has followed. */
    private val HttpResponse.applied: String? get() = headers["Preference-Applied"]

    /** A PROPPATCH body that sets this [property] and another that is always possible. */
    private fun update(property: String) =
        "<propertyupdate xmlns='DAV:'><set><prop>$property<x/></prop></set></propertyupdate>"

    /**
     * [Section 2.1](https://www.rfc-editor.org/rfc/rfc8144.html#section-2.1):
     *
     * > the server SHOULD omit all DAV:propstat XML elements containing a DAV:status XML element of value 404 (Not
     * > Found) \[RFC7231\] from the 207 (Multi-Status) response.
     *
     * In a listing of a large collection, a great part of the answer can say which properties do not exist, and a
     * client that has asked for them can tell that from their absence. The same request is sent without and with the
     * preference. The properties that exist must be the same in both answers, and the missing one may only be in the
     * first.
     */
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

    /**
     * [Section 2.1](https://www.rfc-editor.org/rfc/rfc8144.html#section-2.1):
     *
     * > a REPORT \[RFC3253\] request whose report type results in a 207 (Multi-Status) response
     *
     * The report is `expand-property`
     * ([RFC 3253 section 3.8](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.8)), which is the first in the
     * RFC's list of those that can profit. It asks for the missing property at three places: on the root itself, and on
     * the two resources that a property of the root leads to. So the preference must be followed in the inner answers
     * too, where the name of the property and the 404 must be gone as well.
     *
     * `Vary` has to be there with and without the preference, as RFC 7240 demands
     * ([RFC 7240 section 2](https://www.rfc-editor.org/rfc/rfc7240.html#section-2)).
     */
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

    /**
     * [Section 2.1](https://www.rfc-editor.org/rfc/rfc8144.html#section-2.1):
     *
     * > If the omission of such a DAV:propstat element would result in a DAV:response XML element containing zero
     * > DAV:propstat elements, the server MUST substitute one of the following in its place:
     *
     * [Section 2.1](https://www.rfc-editor.org/rfc/rfc8144.html#section-2.1):
     *
     * > a DAV:propstat element consisting of an empty DAV:prop element and a DAV:status element of value 200 (OK)
     *
     * Without this, the `response` element would have nothing but a URL in it, which is not valid. kdav uses the first
     * of the two forms that are allowed, so a client can read the answer like any other.
     */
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

    /**
     * [Section 2.2](https://www.rfc-editor.org/rfc/rfc8144.html#section-2.2):
     *
     * > the server SHOULD return one of the following responses rather than a 207 (Multi-Status) response:
     *
     * [Section 2.2](https://www.rfc-editor.org/rfc/rfc8144.html#section-2.2):
     *
     * > 204 (No Content) \[RFC7231\]
     *
     * The other form is a 200, preferably with no body, and the test allows both. At the end it makes sure that the
     * property has been set.
     */
    @Test
    fun `2_2 a minimal PROPPATCH has no body if it succeeds`() = webDavTest {
        val body = update("<displayname>My Container</displayname>")
        val response = send("PROPPATCH", "/", body, "Prefer" to MINIMAL)
        assertContains(listOf(HttpStatusCode.NoContent, HttpStatusCode.OK), response.status)
        assertEquals("", response.bodyAsText())
        assertEquals(MINIMAL, response.applied)
        assertEquals("My Container", propfind("/").value("/", "displayname"))
    }

    /**
     * [Section 2.2](https://www.rfc-editor.org/rfc/rfc8144.html#section-2.2):
     *
     * > and all instructions are processed successfully
     *
     * If one of them fails, the client needs to know which. So the answer is the usual 207, with the reason for one
     * property and 424 for the other, and it does not claim that the preference was followed.
     */
    @Test
    fun `2_2 a minimal PROPPATCH that fails is reported in full`() = webDavTest {
        val response = send("PROPPATCH", "/", update("<getetag>x</getetag>"), "Prefer" to MINIMAL)
        assertNull(response.applied)
        val result = multiStatus(response)
        assertEquals(setOf(davName("getetag")), result.properties("/", 403).keys)
        assertEquals(setOf(davName("x")), result.properties("/", 424).keys)
    }

    /**
     * [Section 2.3](https://www.rfc-editor.org/rfc/rfc8144.html#section-2.3):
     *
     * > the server SHOULD return a 201 (Created) \[RFC7231\] response with an empty (zero-length) message body.
     *
     * RFC 5689 lets the server choose whether it sends a body after a success, and this preference decides it. The
     * second collection cannot be created, because one of its properties is protected. There the full answer must come.
     */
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

    /**
     * Checks that [response] has everything that a GET of [path] would: the content, and the headers that describe it.
     *
     * [Section 3](https://www.rfc-editor.org/rfc/rfc8144.html#section-3):
     *
     * > eliminating the need for a subsequent GET request to retrieve the current representation of the resource
     *
     * `Content-Location` must say which resource the content belongs to. For COPY, MOVE and POST that is not the one in
     * the request ([RFC 7240 section 4.2](https://www.rfc-editor.org/rfc/rfc7240.html#section-4.2)).
     */
    private suspend fun WebDavTestScope.assertRepresents(path: String, response: HttpResponse) {
        val expected = send("GET", path)
        assertEquals(expected.bodyAsText(), response.bodyAsText())
        for (name in listOf("ETag", "Last-Modified", "Content-Type", "Content-Length", "Content-Language")) {
            assertEquals(expected.headers[name], response.headers[name], name)
        }
        assertEquals(path, response.headers["Content-Location"])
        assertEquals(REPRESENTATION, response.applied)
    }

    /**
     * [Section 3.1](https://www.rfc-editor.org/rfc/rfc8144.html#section-3.1):
     *
     * > the server SHOULD include an entity representing the current state of the resource in the resulting 201
     * > (Created) or 200 (OK) \[RFC7231\] response.
     *
     * The first PUT creates the file and gets 201. The second replaces it, and gets 200 and not the usual 204, which
     * cannot have a body. The media type and the language must be those that were sent.
     */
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

    /**
     * [Section 3.1](https://www.rfc-editor.org/rfc/rfc8144.html#section-3.1):
     *
     * > the server SHOULD include an entity representing the current state of the resource in the resulting 201
     * > (Created) or 200 (OK) \[RFC7231\] response.
     *
     * The server has chosen the URL, so `Content-Location` is the same as `Location` here.
     */
    @Test
    fun `3_1 POST returns the new representation`() = webDavTest {
        val response = send("POST", "/", "x", "Prefer" to REPRESENTATION, "Content-Type" to "text/x-test")
        assertEquals(HttpStatusCode.Created, response.status)
        assertEquals("x", response.bodyAsText())
        assertRepresents(response.headers["Location"]!!, response)
    }

    /**
     * [Section 3.1](https://www.rfc-editor.org/rfc/rfc8144.html#section-3.1):
     *
     * > The state-changing methods PUT \[RFC7231\], COPY/MOVE \[RFC4918\], PATCH \[RFC5789\], and POST \[RFC5995\] can
     * > be used to create or update a resource.
     *
     * Each method is used twice, first with a new destination (201) and then with one that exists (200). What comes
     * back is the resource at the destination, not the source.
     */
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

    /**
     * [Section 3.2](https://www.rfc-editor.org/rfc/rfc8144.html#section-3.2):
     *
     * > the server SHOULD include an entity representing the current state of the resource in the resulting 412
     * > (Precondition Failed) \[RFC7232\] response.
     *
     * This is for a client that wants to save a file and finds that somebody else has changed it. It gets the other
     * version right away and can compare the two. Five methods are tried, each with three conditions that are false:
     * two of HTTP, and the `If` header of WebDAV, which the RFC does not mention but has the same purpose. The file
     * must have its old content after all of them.
     */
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

    /**
     * [Section 3.2](https://www.rfc-editor.org/rfc/rfc8144.html#section-3.2):
     *
     * > an entity representing the current state of the resource
     *
     * There is no resource, so the condition is false but there is no content to send. The answer has no body and does
     * not claim that the preference was followed.
     */
    @Test
    fun `3_2 a failed condition on an unmapped URL has nothing to return`() = webDavTest {
        val response = send("PUT", "/a", "x", "If-Match" to "*", "Prefer" to REPRESENTATION)
        assertEquals(HttpStatusCode.PreconditionFailed, response.status)
        assertEquals("", response.bodyAsText())
        assertNull(response.applied)
    }

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc8144.html#section-4):
     *
     * > the client wishes for the server to exclude the target (root) resource from processing by the HTTP method and
     * > only apply the HTTP method to the target resource's subordinate resources.
     *
     * [Section 4](https://www.rfc-editor.org/rfc/rfc8144.html#section-4):
     *
     * > this preference only applies when the Depth header field has a value of "1" or "infinity" (either implicitly or
     * > explicitly).
     *
     * A client that opens a folder has often just seen the folder itself in the listing above it. The preference is
     * tried with `1`, `infinity` and without the header, which means `infinity`. Only the target may be missing from
     * the answer.
     */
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

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc8144.html#section-4):
     *
     * > this preference only applies when the Depth header field has a value of "1" or "infinity"
     *
     * With a depth of 0 the target is all there is, so the answer would be empty. The preference has to be ignored, and
     * must not be in `Preference-Applied`.
     */
    @Test
    fun `4 depth-noroot does not apply to Depth 0`() = webDavTest {
        val response = send("PROPFIND", "/", PROPFIND, "Depth" to "0", "Prefer" to "depth-noroot")
        assertEquals(listOf("/"), multiStatus(response).hrefs)
        assertNull(response.applied)
    }

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc8144.html#section-4):
     *
     * > The "depth-noroot" preference MAY be used in conjunction with the "return=minimal" preference in a single
     * > request.
     *
     * [RFC 7240 section 2](https://www.rfc-editor.org/rfc/rfc7240.html#section-2):
     *
     * > If multiple Prefer header fields are used, it is equivalent to a single Prefer header field with the
     * > comma-separated concatenation of all of the tokens.
     *
     * Both are followed, whether they are in one header or in two. Neither the target nor the missing property may be
     * in the answer, and `Preference-Applied` must have both.
     */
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

    /**
     * [RFC 7240 section 2](https://www.rfc-editor.org/rfc/rfc7240.html#section-2):
     *
     * > preference = token \[ BWS "=" BWS word \] \*( OWS ";" \[ OWS parameter \] )
     *
     * [RFC 7240 section 2](https://www.rfc-editor.org/rfc/rfc7240.html#section-2):
     *
     * > A server that does not recognize or is unable to comply with particular preference tokens in the Prefer header
     * > field of a request MUST ignore those tokens and continue processing instead of signaling an error.
     *
     * The first values mean `return=minimal`: in capitals, quoted, with a parameter that has a comma in it, and among
     * preferences that kdav does not know. If a preference is there twice, "only the first instance is to be
     * considered".
     *
     * The others do not mean it. Names can be in any case, but values cannot; the text can be inside a quoted string;
     * the value can be missing; and the header can be nonsense. None of this may be an error, since the client has only
     * expressed a wish.
     */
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

    /**
     * [RFC 7240 section 2](https://www.rfc-editor.org/rfc/rfc7240.html#section-2):
     *
     * > a Vary header field MUST be included in the response listing the Prefer header field regardless of whether the
     * > client actually used Prefer in the request.
     *
     * Without it, a cache could give the short answer to a client that wants the full one.
     */
    @Test
    fun `RFC 7240 2 PROPFIND varies by Prefer whether or not it is used`() = webDavTest {
        for (headers in listOf(emptyArray(), arrayOf("Prefer" to MINIMAL))) {
            assertEquals("Prefer", send("PROPFIND", "/", PROPFIND, "Depth" to "0", *headers).headers["Vary"])
        }
    }
}
