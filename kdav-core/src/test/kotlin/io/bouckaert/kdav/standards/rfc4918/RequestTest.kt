package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.Account
import io.bouckaert.kdav.Authentication
import io.bouckaert.kdav.PasswordHash
import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.User
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.client.clientTest
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.lockInfo
import io.bouckaert.kdav.userWithout
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.request
import io.ktor.http.ContentType
import io.ktor.http.contentType
import javax.xml.namespace.QName
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What holds for requests with any method (RFC 4918
 * [section 8](https://www.rfc-editor.org/rfc/rfc4918.html#section-8)): which error counts if there are several, and how
 * the body is read.
 */
class RequestTest {
    /** A body for PROPPATCH that sets the property `p` in the namespace `urn:x`. */
    private fun set(value: String, more: String = "") =
        "<D:propertyupdate xmlns:D='DAV:'>$more<D:set><D:prop><p xmlns='urn:x'>$value</p></D:prop></D:set>" +
            "</D:propertyupdate>"

    /** The text of the property that [set] sets, or null if it is not there. */
    private suspend fun WebDavTestScope.value(path: String): String? =
        propfind(path).properties(path)[QName("urn:x", "p")]?.textContent

    /**
     * Requests that would each change something, for a file at `/a` that somebody has locked. Without the lock and the
     * [conditions], those for `/a` would succeed. The others cannot, because `/missing` is not there.
     */
    private suspend fun WebDavTestScope.changes(vararg conditions: Pair<String, String>): List<HttpResponse> {
        suspend fun change(method: String, path: String, body: String? = null, vararg more: Pair<String, String>) =
            send(method, path, body) { for ((name, value) in listOf(*conditions, *more)) headers[name] = value }

        return listOf("/a", "/missing/a").flatMap { path ->
            listOf(
                change("PUT", path, "y"),
                change("DELETE", path),
                change("LOCK", path, lockInfo()),
                change("MOVE", path, null, "Destination" to "/b"),
                change("COPY", "/a", null, "Destination" to "$path/b"),
            )
        } + change("PROPPATCH", "/a", set("y")) + change("MKCOL", "/missing/c")
    }

    /**
     * [Section 8.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.1):
     *
     * > Servers MUST return authorization errors in preference to other errors. This avoids leaking information about
     * > protected resources (e.g., a client that finds that a hidden resource exists by seeing a 423 Locked response to
     * > an anonymous request to the resource).
     *
     * Nobody has logged in. The requests are for a locked file and for one that is not there, with and without a
     * condition, and at last with a body that is no XML and a method that does not exist. All must get the same answer,
     * so that nobody can learn from it what there is.
     */
    @Test
    fun `8_1 nobody learns anything without logging in`() {
        val authentication = Authentication(listOf(Account(User("alice"), PasswordHash.of("alice", "x"))))
        webDavTest(authentication = authentication) {
            directory.resolve("a").toFile().writeText("x")
            val answers = changes() + changes("If-Match" to "\"other\"") + changes("If" to "(<urn:x>)") +
                send("PROPFIND", "/a", "no XML") + send("PROPFIND", "/missing") + send("NONSENSE", "/a")
            for (response in answers) {
                assertEquals(401, response.status.value)
                assertNull(response.headers["ETag"])
            }
            assertEquals("x", directory.resolve("a").readText())
        }
    }

    /**
     * [Section 8.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.1):
     *
     * > Servers MUST return authorization errors in preference to other errors.
     *
     * [Section 8.5](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.5):
     *
     * > The server MUST do authorization checks before checking any HTTP conditional header.
     *
     * [Section 10.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.6) says it for `Overwrite`:
     *
     * > The server MUST do authorization checks before checking this or any conditional header.
     *
     * This user is known, but may only read. Without that, the file would be locked (423), the folder would be missing
     * (409 or 404), and the conditions would be false (412). It has to be 403 each time.
     */
    @Test
    fun `8_1 8_5 and 10_6 who may not do something gets 403 whatever else is wrong`() {
        val reading = setOf(Privilege.ReadContent, Privilege.ReadProperties)
        val reader = userWithout("reader", Privilege.entries.toSet() - reading)
        webDavTest(user = { call -> reader.takeIf { "X-Reader" in call.request.headers } }) {
            for (path in listOf("/a", "/b")) send("PUT", path, "x")
            lockToken("/a")
            val asReader = "X-Reader" to "1"
            for (condition in listOf("If-Match" to "\"other\"", "If-None-Match" to "*", "Overwrite" to "F", asReader)) {
                for (response in changes(asReader, condition)) {
                    assertEquals(403, response.status.value, "${response.request.method} $condition")
                }
            }
            for (path in listOf("/a", "/b")) assertEquals("x", text(path))
        }
    }

    /**
     * [Section 8.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.2):
     *
     * > When XML is used for a request or response body, the Content-Type type SHOULD be application/xml.
     * > Implementations MUST accept both text/xml and application/xml in request and response bodies.
     *
     * Several clients send the older `text/xml`. An extended MKCOL looks at the type too, because the body decides what
     * is made. What the server itself sends has to be `application/xml`.
     */
    @Test
    fun `8_2 both media types for XML are accepted`() = webDavTest {
        for ((index, type) in listOf(ContentType.Application.Xml, ContentType.Text.Xml).withIndex()) {
            val content = "<propfind xmlns='DAV:'><propname/></propfind>"
            val found = send("PROPFIND", "/", content.toByteArray()) { contentType(type) }
            assertEquals(207, found.status.value, "$type")
            assertEquals(ContentType.Application.Xml, found.contentType()?.withoutParameters())
            val mkcol = "<mkcol xmlns='DAV:'><set><prop><displayname>n</displayname></prop></set></mkcol>"
            assertEquals(201, send("MKCOL", "/$index", mkcol.toByteArray()) { contentType(type) }.status.value, "$type")
            assertEquals("n", propfind("/$index").value("/$index/", "displayname"))
        }
    }

    /**
     * [Section 8.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.2):
     *
     * > All XML used in either requests or responses MUST be, at minimum, well formed and use namespaces correctly.
     *
     * The first two bodies are the same request, with a prefix and without one. What an element is called depends on
     * the namespace and not on the prefix: in the others, `D:propfind` is an element of something else. One of these is
     * `DAV` without the colon, a mistake that is easy to make.
     */
    @Test
    fun `8_2 elements are recognized by their namespace`() = webDavTest {
        fun body(namespace: String) = "<D:propfind xmlns:D='$namespace'><D:prop><D:resourcetype/></D:prop></D:propfind>"
        val plain = "<propfind xmlns='DAV:'><prop><resourcetype/></prop></propfind>"
        for (body in listOf(body("DAV:"), plain)) {
            assertEquals(setOf(davName("resourcetype")), propfind("/", body = body).properties("/").keys, body)
        }
        val others = listOf(body("DAV"), body("dav:"), body("urn:x"), plain.replace(" xmlns='DAV:'", ""))
        for (body in others) assertEquals(400, send("PROPFIND", "/", body).status.value, body)
    }

    /**
     * [Section 8.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.2):
     *
     * > If a server receives XML that is not well-formed, then the server MUST reject the entire request with a 400
     * > (Bad Request).
     *
     * Each body is right up to the last tag, which is missing or wrong. By then, a server that does things while it
     * reads would have set the property or taken the lock.
     */
    @Test
    fun `8_2 nothing is done if the XML breaks off`() = webDavTest {
        send("PUT", "/a", "x")
        val bodies = listOf(
            "PROPPATCH" to set("y"), "LOCK" to lockInfo(), "PROPFIND" to "<propfind xmlns='DAV:'><allprop/></propfind>",
            "MKCOL" to "<mkcol xmlns='DAV:'><set><prop><displayname>n</displayname></prop></set></mkcol>",
        )
        for ((method, body) in bodies) {
            val path = if (method == "MKCOL") "/c" else "/a"
            for (broken in listOf(body.substringBeforeLast("</"), body.substringBeforeLast("</") + "</other>")) {
                val response = send(method, path, broken.toByteArray()) { contentType(ContentType.Application.Xml) }
                assertEquals(400, response.status.value, "$method $broken")
            }
        }
        assertNull(value("/a"))
        assertEquals(emptyList(), activeLocks("/a"))
        assertFalse(isMapped("/c"))
    }

    /**
     * [Section 8.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.4):
     *
     * > Servers MUST examine all requests for a body, even when a body was not expected. In cases where a request body
     * > is present but would be ignored by a server, the server MUST reject the request with 415 (Unsupported Media
     * > Type).
     *
     * With the body, the client wants something that kdav does not know, like deleting only a part of a folder. If kdav
     * overlooked this, it would delete all of it. It makes no difference if the client does not say how long the body
     * is.
     */
    @Test
    fun `8_4 a body that would be ignored is refused`() = clientTest {
        expect(201, "MKCOL /c")
        expect(201, "PUT /c/a", body = "x")
        val body = "<propertybehavior xmlns='DAV:'><keepalive>*</keepalive></propertybehavior>" // from RFC 2518
        for (request in listOf("DELETE /c", "COPY /c", "MOVE /c", "GET /c/a", "OPTIONS /c", "UNLOCK /c")) {
            for (headers in listOf(emptyArray(), arrayOf("Transfer-Encoding: chunked"))) {
                val more = arrayOf("Destination: /d", "Lock-Token: <urn:uuid:none>", "Content-Type: text/xml")
                expect(415, request, *more, *headers, body = body)
            }
        }
        assertEquals("x", directory.resolve("c/a").readText())
        assertFalse(directory.resolve("d").exists())
    }

    /**
     * [Section 8.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.4), as above:
     *
     * > In cases where a request body is present but would be ignored by a server
     *
     * Many clients say with each request that its body has no bytes, and some give it a media type. There is nothing to
     * ignore then.
     */
    @Test
    fun `8_4 an empty body is no body`() = clientTest {
        for (headers in listOf(emptyArray(), arrayOf("Transfer-Encoding: chunked"))) {
            expect(201, "PUT /a", body = "x")
            val type = "Content-Type: application/octet-stream"
            expect(201, "COPY /a", "Destination: /b", type, *headers, body = "")
            expect(204, "MOVE /b", "Destination: /a", type, *headers, body = "")
            for (request in listOf("GET /a", "OPTIONS /a")) expect(200, request, type, *headers, body = "")
            expect(204, "DELETE /a", type, *headers, body = "")
        }
    }

    /**
     * [Section 9.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.2):
     *
     * > Responses to this method MUST NOT be cached.
     *
     * The RFC says this about each of the methods that change something. No cache keeps such answers by itself, but one
     * could if the server sent when they expire.
     */
    @Test
    fun `9_2 to 9_11 no answer to a change says that it can be cached`() = webDavTest {
        send("PUT", "/a", "x")
        val token = lockToken("/a")
        send("PUT", "/b", "x")
        val answers = listOf(
            send("PROPPATCH", "/b", set("y")), send("MKCOL", "/c"), send("DELETE", "/c"), unlock("/a", token),
            transfer("COPY", "/a", "/c"), transfer("MOVE", "/c", "/d"), lock("/a"),
        )
        for (response in answers) {
            assertTrue(response.status.value in 200..299)
            val method = "${response.request.method}"
            for (name in listOf("Cache-Control", "Expires")) assertNull(response.headers[name], method)
        }
    }

    /**
     * [Section 17](https://www.rfc-editor.org/rfc/rfc4918.html#section-17):
     *
     * > clients and servers MUST process received XML documents as if unexpected elements and attributes (and all
     * > children of unrecognized elements) were not there.
     *
     * [Section 17](https://www.rfc-editor.org/rfc/rfc4918.html#section-17):
     *
     * > Processing instructions in XML SHOULD be ignored by recipients.
     *
     * [Section 17](https://www.rfc-editor.org/rfc/rfc4918.html#section-17):
     *
     * > Element ordering is irrelevant unless otherwise stated
     *
     * The tests of PROPFIND and PROPPATCH have unknown elements too. Here it is a LOCK, with comments and instructions
     * at every place where they can be, and an unknown element that has another `lockscope` in it. The elements are in
     * another order than in the examples. What the client gets must be the lock that is left without all this.
     */
    @Test
    fun `17 what does not belong in the XML is ignored`() = webDavTest {
        val unknown = "<x:new xmlns:x='urn:x'><D:lockscope><D:shared/></D:lockscope></x:new>"
        val extra = "<?php echo 1 ?><!-- </D:lockinfo> -->$unknown"
        val body = "<?xml version='1.0'?><?xml-stylesheet href='x'?><!-- a -->" +
            "<D:lockinfo xmlns:D='DAV:' new='1'>$extra<D:locktype>$extra<D:write/></D:locktype><D:owner>me</D:owner>" +
            "<D:lockscope a='b'><D:exclusive>$extra</D:exclusive></D:lockscope>$extra</D:lockinfo><?end?>"
        val lock = activeLocks(lock("/a", body = body)).single()
        assertEquals("exclusive", lock.scope)
        assertEquals("write", lock.type)
        assertEquals("me", lock.owner?.textContent)
    }

    /**
     * [Section 19](https://www.rfc-editor.org/rfc/rfc4918.html#section-19):
     *
     * > requires that XML processors read XML elements encoded, at minimum, using the UTF-8 \[RFC3629\] and UTF-16
     * > \[RFC2781\] encodings of the ISO 10646 multilingual plane.
     *
     * [Section 19](https://www.rfc-editor.org/rfc/rfc4918.html#section-19):
     *
     * > WebDAV applications MUST support the character set tagging, character set encoding, and the language tagging
     * > functionality of the XML specification.
     *
     * The same property is sent in UTF-8, in both kinds of UTF-16, and in an older encoding that the first line of the
     * XML names. The value has a letter that all of them can write.
     */
    @Test
    fun `19 XML can be in several encodings`() = webDavTest {
        val declared = "<?xml version='1.0' encoding='ISO-8859-1'?>"
        val bodies = mapOf(
            "UTF-8" to set("é1").toByteArray(),
            "UTF-16, big end first" to set("é2").toByteArray(Charsets.UTF_16),
            "UTF-16, little end first" to byteArrayOf(-1, -2) + set("é3").toByteArray(Charsets.UTF_16LE),
            "ISO 8859-1" to (declared + set("é4")).toByteArray(Charsets.ISO_8859_1),
        )
        send("PUT", "/a", "x")
        var number = 0
        for ((encoding, body) in bodies) {
            val response = send("PROPPATCH", "/a", body) { contentType(ContentType.Application.Xml) }
            assertEquals(207, response.status.value, encoding)
            assertEquals("é${++number}", value("/a"), encoding)
        }
    }
}
