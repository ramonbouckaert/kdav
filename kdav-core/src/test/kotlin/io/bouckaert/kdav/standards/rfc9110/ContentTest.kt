package io.bouckaert.kdav.standards.rfc9110

import io.bouckaert.kdav.encoded
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The headers that describe the content of a request (RFC 9110
 * [section 8](https://www.rfc-editor.org/rfc/rfc9110.html#section-8)). The tests of RFC 4918 have more about the media
 * type and the language, which become properties.
 */
class ContentTest {
    /** The methods that take content, with some that is accepted. */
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
     * The header says that the content is compressed, and the file is what comes out when this is undone. If kdav
     * cannot do that and stored the compressed content without a word, everybody would get that instead of the file.
     * So it has to refuse, and to say what it does know. Nobody compresses anything twice, so it does not know that
     * either.
     */
    @Test
    fun `8_4 content is refused if it is compressed in a way that kdav does not know`() = webDavTest {
        send("PUT", "/a", "old")
        for (coding in listOf("br", "deflate", "gzip, br", "gzip, gzip")) for ((method, content) in withContent) {
            val response = send(method, "/a", content) { headers["Content-Encoding"] = coding }
            assertEquals(415, response.status.value, "$method $coding")
            assertEquals("zstd, gzip", response.headers["Accept-Encoding"], "$method $coding")
        }
        assertEquals("old", text("/a"))
        assertEquals(415, status("PUT", "/new", "Content-Encoding" to "br", body = "x"))
        assertFalse(isMapped("/new"))
    }

    /**
     * [Section 8.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.4):
     *
     * > The "Content-Encoding" header field indicates what content codings have been applied to the representation,
     * > beyond those inherent in the media type, and thus what decoding mechanisms have to be applied in order to
     * > obtain data in the media type referenced by the Content-Type header field.
     *
     * [Section 8.4.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.4.1):
     *
     * > All content codings are case-insensitive
     *
     * [Section 8.4.1.3](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.4.1.3):
     *
     * > A recipient SHOULD consider "x-gzip" to be equivalent to "gzip".
     *
     * The same file and the same XML have to arrive as if they had not been compressed. The program `gzip` can write
     * several files into one, which count as one, and so can `zstd`.
     */
    @Test
    fun `8_4 compressed content means what it was before`() = webDavTest {
        val codings = listOf("gzip", "zstd", "X-GZIP", "Zstd", "identity, gzip")
        for (coding in codings) for ((method, content) in withContent) {
            val name = if ("zstd".equals(coding, ignoreCase = true)) "zstd" else "gzip"
            send("PUT", "/a", "old")
            val response = send(method, "/a", content.encodeToByteArray().encoded(name)) {
                headers["Content-Encoding"] = coding
            }
            assertEquals(if (method == "PUT") 204 else 207, response.status.value, "$method $coding")
            assertEquals(if (method == "PUT") content else "old", text("/a"), "$method $coding")
        }
        val large = (0 until 100_000).joinToString("\n")
        val halves = large.chunked(large.length / 2 + 1).map { it.toByteArray() }
        for (coding in listOf("gzip", "zstd")) {
            val content = halves.map { it.encoded(coding) }.reduce { first, second -> first + second }
            assertEquals(204, send("PUT", "/a", content) { headers["Content-Encoding"] = coding }.status.value)
            assertEquals(large, text("/a"))
            assertNull(send("GET", "/a").headers["Content-Encoding"])
        }
    }

    /**
     * [Section 15.5.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.5.1):
     *
     * > The 400 (Bad Request) status code indicates that the server cannot or will not process the request due to
     * > something that is perceived to be a client error
     *
     * The content is not what the header says, it has been changed, or the end is missing. If the file were replaced by
     * what is there, nobody would know that the rest is lost.
     */
    @Test
    fun `15_5_1 compressed content that is not valid or not complete is refused`() = webDavTest {
        send("PUT", "/a", "old")
        for (coding in listOf("gzip", "zstd")) for ((method, content) in withContent) {
            val encoded = content.encodeToByteArray().encoded(coding)
            for (wrong in listOf(content.toByteArray(), encoded.copyOf(encoded.size - 1), encoded + 1)) {
                val response = send(method, "/a", wrong) { headers["Content-Encoding"] = coding }
                assertEquals(400, response.status.value, "$method $coding")
            }
        }
        assertEquals("old", text("/a"))
    }

    /**
     * [Section 15.5.14](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.5.14):
     *
     * > The 413 (Content Too Large) status code indicates that the server is refusing to process a request because the
     * > request content is larger than the server is willing or able to process.
     *
     * XML is kept in memory, so there is a limit. A few thousand bytes can become very many when they are not
     * compressed anymore, and those have to count.
     */
    @Test
    fun `15_5_14 XML has to be small enough before it is compressed`() = webDavTest {
        val start = "<propfind xmlns='DAV:'><propname/></propfind>"
        for (coding in listOf("gzip", "zstd")) for ((size, status) in listOf(1 shl 20 to 207, (1 shl 20) + 1 to 413)) {
            val content = start.padEnd(size).toByteArray().encoded(coding)
            assertTrue(content.size < 10_000)
            val response = send("PROPFIND", "/", content) { headers["Content-Encoding"] = coding }
            assertEquals(status, response.status.value, "$coding $size")
        }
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
     * [Section 8.6](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.6):
     *
     * > Aside from the cases defined above, in the absence of Transfer-Encoding, an origin server SHOULD send a
     * > Content-Length header field when the content size is known prior to sending the complete header section. This
     * > will allow downstream recipients to measure transfer progress, know when a received message is complete, and
     * > potentially reuse the connection for additional requests.
     *
     * kdav writes these answers itself. As long as they are short, it finishes them first, so that it knows. Most of
     * what clients ask for is like that, and some proxies need much longer for an answer without a length.
     */
    @Test
    fun `8_6 short answers say how long they are`() = webDavTest {
        send("PUT", "/a.txt", "some text ".repeat(200))
        repeat(20) { send("PUT", "/file$it", "x") }
        val change = "<propertyupdate xmlns='DAV:'><set><prop><x/></prop></set></propertyupdate>"
        val search = "<searchrequest xmlns='DAV:'><basicsearch><select><allprop/></select><from><scope><href>/</href>" +
            "<depth>infinity</depth></scope></from></basicsearch></searchrequest>"
        suspend fun ask(method: String, path: String, vararg headers: Pair<String, String>, body: String? = null) =
            send(method, path, body) { headers.forEach { (name, value) -> this.headers[name] = value } }

        for (coding in listOf("identity", "gzip", "zstd")) {
            val accepted = "Accept-Encoding" to coding
            val answers = listOf(
                ask("PROPFIND", "/a.txt", accepted, "Depth" to "0"), ask("PROPFIND", "/", accepted, "Depth" to "1"),
                ask("PROPPATCH", "/a.txt", accepted, body = change), ask("SEARCH", "/", accepted, body = search),
                ask("GET", "/a.txt", accepted), ask("GET", "/a.txt", "Range" to "kdav-$coding=0-1500"),
            )
            for (answer in answers) {
                assertTrue(answer.status.value in listOf(200, 206, 207), "$answer")
                assertEquals("${answer.bodyAsBytes().size}", answer.headers["Content-Length"], "$coding $answer")
            }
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
