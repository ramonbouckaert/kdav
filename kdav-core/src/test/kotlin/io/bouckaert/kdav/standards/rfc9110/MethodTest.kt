package io.bouckaert.kdav.standards.rfc9110

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.client.clientTest
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What RFC 9110 [section 9](https://www.rfc-editor.org/rfc/rfc9110.html#section-9) says about methods, as far as WebDAV
 * leaves it as it is. The tests of RFC 4918 have more about GET, HEAD, PUT and DELETE.
 */
class MethodTest {
    private val HttpResponse.allowed: Set<String>
        get() = headers.getAll("Allow")!!.flatMap { it.split(',') }.map { it.trim() }.toSet()

    /** The ETag and the date of this answer. */
    private val HttpResponse.validators: List<String?> get() = listOf("ETag", "Last-Modified").map { headers[it] }

    /**
     * [Section 8.8](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.8):
     *
     * > In a successful response to a state-changing request, validator fields describe the new representation that has
     * > replaced the prior selected representation as a result of processing the request.
     *
     * Each of these requests makes another version of the file: PUT the first one, then PATCH with a longer end, and
     * PROPPATCH with another date. The last PROPPATCH changes neither the content nor the date. After each, GET must
     * have the same ETag and date as the answer. A folder has no content that these could be about.
     */
    @Test
    fun `8_8 the answer to a change has the validators of the new version`() = webDavTest {
        suspend fun check(method: String, body: String, vararg headers: Pair<String, String>): List<String?> {
            val answer = send(method, "/a", body) { for ((name, value) in headers) this.headers[name] = value }
            assertEquals(send("GET", "/a").validators, answer.validators, "$method $body")
            assertFalse(null in answer.validators, "$method $body")
            return answer.validators
        }
        fun set(property: String) =
            "<propertyupdate xmlns='DAV:'><set><prop>$property</prop></set></propertyupdate>"

        val created = check("PUT", "hello")
        val partial = "application/x-sabredav-partialupdate"
        val longer = check("PATCH", " world", "Content-Type" to partial, "X-Update-Range" to "append")
        assertNotEquals(created.first(), longer.first())
        val minimal = "Prefer" to "return=minimal"
        val dated = check("PROPPATCH", set("<lastmodified>1000000000000</lastmodified>"), minimal)
        assertNotEquals(longer.first(), dated.first())
        assertEquals("Sun, 09 Sep 2001 01:46:40 GMT", dated.last())
        val name = set("<displayname>a</displayname>")
        assertEquals(dated, check("PROPPATCH", name, minimal))
        val folder = send("PROPPATCH", "/", name) { headers["Prefer"] = "return=minimal" }
        assertEquals(204, folder.status.value)
        assertEquals(listOf(null, null), folder.validators)
    }

    /**
     * [Section 9.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-9.1):
     *
     * > An origin server that receives a request method that is unrecognized or not implemented SHOULD respond with the
     * > 501 (Not Implemented) status code.
     *
     * [Section 9.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-9.1):
     *
     * > The method token is case-sensitive
     *
     * The first methods belong to parts of WebDAV that kdav does not have. The next is made up. The last two are others
     * than `GET` and `DELETE`, so the file must still be there.
     */
    @Test
    fun `9_1 a method that is not known gets 501`() = webDavTest {
        send("PUT", "/a", "x")
        for (method in listOf("VERSION-CONTROL", "CHECKOUT", "CHECKIN", "UPDATE", "NONSENSE", "get", "Delete")) {
            for (path in listOf("/", "/a", "/none")) assertEquals(501, status(method, path), "$method $path")
        }
        assertEquals("x", text("/a"))
    }

    /**
     * [Section 9.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-9.1):
     *
     * > An origin server that receives a request method that is recognized and implemented, but not allowed for the
     * > target resource, SHOULD respond with the 405 (Method Not Allowed) status code.
     *
     * [Section 15.5.6](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.5.6):
     *
     * > The origin server MUST generate an Allow header field in a 405 response containing a list of the target
     * > resource's currently supported methods.
     *
     * OPTIONS says which methods a file has, and which a folder. The ones that only one of them has are tried on the
     * other. Each must get a 405, with the same list as in the answer to OPTIONS. BIND, UNBIND and REBIND are left out,
     * because RFC 5842 has an error of its own for a target that is not a folder.
     */
    @Test
    fun `9_1 and 15_5_6 a method that is not allowed gets 405 with those that are`() = webDavTest {
        send("PUT", "/a", "x")
        send("MKCOL", "/c")
        val (file, folder) = listOf("/a", "/c").map { send("OPTIONS", it).allowed }
        assertTrue("PUT" in file - folder && "POST" in folder - file, "$file, $folder")
        for ((path, own, other) in listOf(Triple("/a", file, folder), Triple("/c", folder, file))) {
            for (method in other - own - setOf("BIND", "UNBIND", "REBIND")) {
                val response = send(method, path)
                assertEquals(405, response.status.value, "$method $path")
                assertEquals(own, response.allowed, "$method $path")
            }
        }
    }

    /**
     * [Section 9.3.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-9.3.4):
     *
     * > An origin server MUST NOT send a validator field (Section 8.8), such as an ETag or Last-Modified field, in a
     * > successful response to PUT unless the request's representation data was saved without any transformation
     * > applied to the content ... and the validator field value reflects the new representation.
     *
     * kdav does send both. So a client may keep what it has uploaded and never ask for it again. For that to be
     * right, GET has to return the same ones and each byte as it was. The content has all of the 256 possible bytes,
     * and begins and ends with some that programs like to change: a byte order mark, and line ends of two kinds.
     */
    @Test
    fun `9_3_4 a file is stored as it was sent, and has the validators that PUT returned`() = webDavTest {
        val content = byteArrayOf(-17, -69, -65) + ByteArray(256) { it.toByte() } + "\r\n\n\r ".toByteArray()
        for (type in listOf("text/plain; charset=utf-16", "application/xml", "application/octet-stream")) {
            val put = send("PUT", "/a", content) { headers["Content-Type"] = type }
            val get = send("GET", "/a")
            assertContentEquals(content, get.bodyAsBytes(), type)
            assertEquals(put.validators, get.validators, type)
            assertFalse(null in put.validators, type)
        }
    }

    /**
     * [Section 9.3.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-9.3.4):
     *
     * > an origin server SHOULD ignore unrecognized header and trailer fields received in a PUT request (i.e., not save
     * > them as part of the resource state).
     *
     * Such a header is sent before the content and another after it. The upload must work, and GET must have neither.
     */
    @Test
    fun `9_3_4 unknown headers are ignored and not kept`() = clientTest {
        val answer = sendRaw(
            "PUT /a HTTP/1.1", "Host: localhost", "X-Unknown: 1", "Transfer-Encoding: chunked", "Trailer: X-Later", "",
            "1", "x", "0", "X-Later: 2", "", "",
        )
        assertEquals(201, answer.status)
        val get = expect(200, "GET /a")
        assertEquals("x", get.text)
        for (name in listOf("X-Unknown", "X-Later")) assertNull(get[name], name)
    }

    /**
     * [Section 9.3.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-9.3.4):
     *
     * > If the origin server will not make the requested PUT state change to the target resource and instead wishes to
     * > have it applied to a different resource, such as when the resource has been moved to a different URI, then the
     * > origin server MUST send an appropriate 3xx (Redirection) response
     *
     * The URL is a redirect reference (RFC 4437). The server must not store the content at the other URL by itself.
     */
    @Test
    fun `9_3_4 a PUT for a file elsewhere is redirected`() = webDavTest {
        send("PUT", "/a", "x")
        redirect("/ref", "/a")
        val response = send("PUT", "/ref", "y")
        assertEquals(302, response.status.value)
        assertEquals("http://localhost/a", response.headers["Location"])
        assertEquals("x", text("/a"))
    }

    /**
     * [Section 9.3.7](https://www.rfc-editor.org/rfc/rfc9110.html#section-9.3.7):
     *
     * > A server generating a successful response to OPTIONS SHOULD send any header that might indicate optional
     * > features implemented by the server and applicable to the target resource (e.g., Allow)
     *
     * For a file, for a folder, and for a URL where there is nothing yet, the methods in `Allow` must be ones that the
     * server knows. So none of them may get a 501 or a 405, whatever else is wrong with a request that has nothing but
     * the method.
     */
    @Test
    fun `9_3_7 every method that OPTIONS lists is there`() = webDavTest {
        suspend fun WebDavTestScope.prepare(path: String) = when (path) {
            "/a" -> send("PUT", path, "x")
            "/c" -> send("MKCOL", path)
            else -> send("DELETE", path)
        }
        for (path in listOf("/a", "/c", "/none")) {
            val methods = send("OPTIONS", path.also { prepare(it) }).allowed
            assertTrue("OPTIONS" in methods, path)
            for (method in methods) {
                prepare(path)
                val status = status(method, path)
                assertTrue(status != 501 && status != 405, "$method $path: $status")
                send("DELETE", path)
            }
        }
    }

    /**
     * [Section 10.1.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-10.1.1):
     *
     * > Upon receiving an HTTP/1.1 (or later) request that has a method, target URI, and complete header section that
     * > contains a 100-continue expectation and an indication that request content will follow, an origin server MUST
     * > send either: ... an immediate 100 (Continue) response to encourage the client to send the request content.
     *
     * [Section 10.1.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-10.1.1):
     *
     * > The origin server MUST NOT wait for the content before sending the 100 (Continue) response.
     *
     * A client that sends this header waits for an answer before it sends the content. First it only sends the headers,
     * and the server must answer although there is nothing in the file yet. If both waited, the upload would hang.
     */
    @Test
    fun `10_1_1 a client can wait for the server before it sends a file`() = clientTest {
        val early = sendRaw("PUT /a HTTP/1.1", "Host: localhost", "Content-Length: 1", "Expect: 100-continue", "", "")
        assertEquals(100, early.status)
        assertEquals(201, sendRaw("x").status)
        assertEquals("x", expect(200, "GET /a").text)
    }
}
