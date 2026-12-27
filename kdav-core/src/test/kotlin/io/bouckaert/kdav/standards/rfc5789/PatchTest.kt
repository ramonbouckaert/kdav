package io.bouckaert.kdav.standards.rfc5789

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * PATCH, which changes a part of a resource (RFC 5789).
 *
 * The RFC leaves open what the body looks like, and lets the media type say that. kdav has only one format, in which
 * the body is a piece of the file, and the header `X-Update-Range` says where that goes. It comes from SabreDAV, and no
 * RFC describes it. `PatchMethodTest` has the details of it.
 */
class PatchTest {
    /** The media type of the only format that kdav has. */
    private val format = "application/x-sabredav-partialupdate"

    /** Puts [body] in the file at [path], from the byte with the number [first]. */
    private suspend fun WebDavTestScope.patch(
        path: String,
        first: Int,
        body: String,
        vararg headers: Pair<String, String>,
    ): HttpResponse = send("PATCH", path, body.toByteArray()) {
        this.headers["Content-Type"] = format
        this.headers["X-Update-Range"] = "bytes=$first-"
        for ((name, value) in headers) this.headers[name] = value
    }

    /**
     * [Section 2](https://www.rfc-editor.org/rfc/rfc5789.html#section-2):
     *
     * > The PATCH method requests that a set of changes described in the request entity be applied to the resource
     * > identified by the Request-URI.
     *
     * [Section 2.1](https://www.rfc-editor.org/rfc/rfc5789.html#section-2.1):
     *
     * > The 204 response code is used because the response does not carry a message body
     *
     * [Section 2.1](https://www.rfc-editor.org/rfc/rfc5789.html#section-2.1):
     *
     * > the ETag response header field contains the ETag for the entity created by applying the PATCH
     *
     * What is before and after the new part must still be there. The client gets the entity tag at once, so that it can
     * go on changing the file without asking whether somebody else has done so too.
     */
    @Test
    fun `2 PATCH changes a part of a resource`() = webDavTest {
        val old = send("PUT", "/file.txt", "one two three").headers["ETag"]!!
        val response = patch("/file.txt", 4, "TWO", "If-Match" to old)
        assertEquals(HttpStatusCode.NoContent, response.status)
        val changed = send("GET", "/file.txt")
        assertEquals("one TWO three", changed.bodyAsText())
        assertEquals(changed.headers["ETag"], response.headers["ETag"])
        assertNotEquals(old, response.headers["ETag"])
    }

    /**
     * [Section 2](https://www.rfc-editor.org/rfc/rfc5789.html#section-2):
     *
     * > If the Request-URI does not point to an existing resource, the server MAY create a new resource, depending on
     * > the patch document type (whether it can logically modify a null resource) and permissions, etc.
     *
     * [Section 2.2](https://www.rfc-editor.org/rfc/rfc5789.html#section-2.2):
     *
     * > Resource not found: Can be specified with a 404 (Not Found) status code when the client attempted to apply a
     * > patch document to a non-existent resource, but the patch document chosen cannot be applied to a non-existent
     * > resource.
     *
     * With nothing before it, a piece can be a whole file. The other one belongs after three bytes that nobody has
     * sent, so the client must be wrong about what is there.
     */
    @Test
    fun `2 and 2_2 PATCH creates a resource only from its start`() = webDavTest {
        assertEquals(HttpStatusCode.Created, patch("/new", 0, "abc").status)
        assertEquals("abc", text("/new"))
        assertEquals(HttpStatusCode.NotFound, patch("/other", 3, "def").status)
        assertEquals(HttpStatusCode.NotFound, send("GET", "/other").status)
    }

    /**
     * [Section 2](https://www.rfc-editor.org/rfc/rfc5789.html#section-2):
     *
     * > Note that entity-headers contained in the request apply only to the contained patch document and MUST NOT be
     * > applied to the resource being modified.
     *
     * The file has a media type and a language, and the request has others. Those are only about the body of the
     * request. A file that PATCH creates must not have them either, or it would have the type of the format.
     */
    @Test
    fun `2 the headers of the request are not those of the resource`() = webDavTest {
        send("PUT", "/a", "one two") {
            headers["Content-Type"] = "image/x-test"
            headers["Content-Language"] = "en"
        }
        assertEquals(HttpStatusCode.NoContent, patch("/a", 4, "TWO", "Content-Language" to "de").status)
        val changed = send("GET", "/a")
        assertEquals("image/x-test" to "en", changed.headers["Content-Type"] to changed.headers["Content-Language"])
        patch("/new", 0, "abc", "Content-Language" to "de")
        val created = send("GET", "/new")
        assertNotEquals(format, created.headers["Content-Type"])
        assertEquals(null, created.headers["Content-Language"])
    }

    /**
     * [Section 2.2](https://www.rfc-editor.org/rfc/rfc5789.html#section-2.2):
     *
     * > Unsupported patch document: Can be specified using a 415 (Unsupported Media Type) response when the client
     * > sends a patch document format that the server does not support for the resource identified by the Request-URI.
     * > Such a response SHOULD include an Accept-Patch response header
     *
     * One request has the format of another standard, and the other does not say what it has. If kdav guessed, it could
     * write instructions into the file instead of following them.
     */
    @Test
    fun `2_2 an unsupported format fails with 415`() = webDavTest {
        send("PUT", "/a", "{}")
        for (type in listOf("application/json-patch+json", null)) {
            val response = send("PATCH", "/a", "[]".toByteArray()) {
                if (type != null) headers["Content-Type"] = type
                headers["X-Update-Range"] = "bytes=0-"
            }
            assertEquals(HttpStatusCode.UnsupportedMediaType, response.status, type)
            assertEquals(format, response.headers["Accept-Patch"], type)
        }
        assertEquals("{}", text("/a"))
    }

    /**
     * [Section 2.2](https://www.rfc-editor.org/rfc/rfc5789.html#section-2.2):
     *
     * > Conflicting modification: When a client uses either the If-Match or If-Unmodified-Since header to define a
     * > precondition, and that precondition failed, then the 412 (Precondition Failed) error is most helpful to the
     * > client.
     *
     * Two clients have read the same version and change it. The second one would put its piece into a file that is not
     * what it has seen, which can leave nonsense, so it has to find out.
     */
    @Test
    fun `2_2 a change to another version fails with 412`() = webDavTest {
        val seen = send("PUT", "/a", "one two three").headers["ETag"]!!
        assertEquals(HttpStatusCode.NoContent, patch("/a", 0, "four", "If-Match" to seen).status)
        assertEquals(HttpStatusCode.PreconditionFailed, patch("/a", 4, "TWO", "If-Match" to seen).status)
        assertEquals("fourtwo three", text("/a"))
    }

    /**
     * [Section 3](https://www.rfc-editor.org/rfc/rfc5789.html#section-3):
     *
     * > A server can advertise its support for the PATCH method by adding it to the listing of allowed methods in the
     * > "Allow" OPTIONS response header defined in HTTP/1.1.
     *
     * [Section 3.1](https://www.rfc-editor.org/rfc/rfc5789.html#section-3.1):
     *
     * > Accept-Patch SHOULD appear in the OPTIONS response for any resource that supports the use of the PATCH method.
     * > The presence of the Accept-Patch header in response to any method is an implicit indication that PATCH is
     * > allowed on the resource identified by the Request-URI.
     *
     * So a file must have both, and a URL where a file could be. A collection must have neither.
     */
    @Test
    fun `3 OPTIONS says where PATCH works, and with what`() = webDavTest {
        send("PUT", "/a", "x")
        for (path in listOf("/a", "/unmapped")) {
            val response = send("OPTIONS", path)
            assertContains(response.headers["Allow"]!!.split(", "), "PATCH", path)
            assertEquals(format, response.headers["Accept-Patch"], path)
        }
        val collection = send("OPTIONS", "/")
        assertEquals(false, "PATCH" in collection.headers["Allow"]!!.split(", "))
        assertEquals(null, collection.headers["Accept-Patch"])
    }
}
