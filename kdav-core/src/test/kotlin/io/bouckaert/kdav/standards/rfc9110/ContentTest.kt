package io.bouckaert.kdav.standards.rfc9110

import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * The headers that describe the content of a request (RFC 9110
 * [section 8](https://www.rfc-editor.org/rfc/rfc9110.html#section-8)). The tests of RFC 4918 have more about the media
 * type and the language, which become properties.
 */
class ContentTest {
    /** The methods that take content, with some that would be accepted if it were not compressed. */
    private val withContent = mapOf(
        "PUT" to "x",
        "PROPPATCH" to "<propertyupdate xmlns='DAV:'><set><prop><x/></prop></set></propertyupdate>",
        "PROPFIND" to "<propfind xmlns='DAV:'><propname/></propfind>",
    )

    /**
     * [Section 8.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.4):
     *
     * > An origin server MAY respond with a status code of 415 (Unsupported Media Type) if a representation in the
     * > request message has a content coding that is not acceptable.
     *
     * [Section 12.5.3](https://www.rfc-editor.org/rfc/rfc9110.html#section-12.5.3):
     *
     * > Servers that fail a request due to an unsupported content coding ought to respond with a 415 (Unsupported Media
     * > Type) status and include an Accept-Encoding header field in that response, allowing clients to distinguish
     * > between issues related to content codings and media types.
     *
     * The header says that the content is compressed, and the file is what comes out when this is undone. kdav cannot
     * do that. If it stored the compressed content without a word, everybody would get that instead of the file. So it
     * has to refuse, and to say how it does work: not compressed.
     */
    @Test
    fun `8_4 compressed content is refused`() = webDavTest {
        send("PUT", "/a", "old")
        for (coding in listOf("gzip", "br", "X-GZIP", "identity, gzip")) for ((method, content) in withContent) {
            val response = send(method, "/a", content) { headers["Content-Encoding"] = coding }
            assertEquals(415, response.status.value, "$method $coding")
            assertEquals("identity", response.headers["Accept-Encoding"], "$method $coding")
        }
        assertEquals("old", text("/a"))
        assertEquals(415, status("PUT", "/new", "Content-Encoding" to "gzip", body = "x"))
        assertFalse(isMapped("/new"))
    }

    /**
     * [Section 8.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.4):
     *
     * > Note that the coding named "identity" is reserved for its special role in Accept-Encoding and thus SHOULD NOT
     * > be included.
     *
     * Some clients include it nevertheless. It means that the content is not compressed, so that is no reason to refuse
     * it.
     */
    @Test
    fun `8_4 content that is only said to be encoded is accepted`() = webDavTest {
        send("PUT", "/a", "old")
        for (coding in listOf("identity", "Identity", "")) for ((method, content) in withContent) {
            val status = if (method == "PUT") 204 else 207
            assertEquals(status, status(method, "/a", "Content-Encoding" to coding, body = content), "$method $coding")
        }
        assertEquals("x", text("/a"))
        assertNull(send("GET", "/a").headers["Content-Encoding"])
    }

    /**
     * [Section 12.5.3](https://www.rfc-editor.org/rfc/rfc9110.html#section-12.5.3):
     *
     * > In order to avoid confusion with issues related to media types, servers that fail a request with a 415 status
     * > for reasons unrelated to content codings MUST NOT include the Accept-Encoding header field.
     *
     * A PATCH in a format that kdav does not have, an extended MKCOL that is not XML, and a DELETE with content.
     */
    @Test
    fun `12_5_3 other reasons for 415 have no Accept-Encoding`() = webDavTest {
        send("PUT", "/a", "x")
        for ((method, path) in listOf("PATCH" to "/a", "MKCOL" to "/c", "DELETE" to "/a")) {
            val response = send(method, path, "x") { headers["Content-Type"] = "text/x-other" }
            assertEquals(415, response.status.value, method)
            assertNull(response.headers["Accept-Encoding"], method)
        }
    }

    /**
     * [Section 8.7](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.7):
     *
     * > An origin server that receives a Content-Location field in a request message MUST treat the information as
     * > transitory request context rather than as metadata to be saved verbatim as part of the representation. ...
     * > However, an origin server MUST NOT use such context information to alter the request semantics.
     *
     * The client says that the content comes from `/b`. It must still be stored at the URL of the request, and later
     * nobody may be told that it is at `/b`.
     */
    @Test
    fun `8_7 Content-Location in a request changes nothing`() = webDavTest {
        assertEquals(201, status("PUT", "/a", "Content-Location" to "/b", body = "x"))
        assertFalse(isMapped("/b"))
        assertNull(send("GET", "/a").headers["Content-Location"])
    }
}
