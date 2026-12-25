package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import java.nio.ByteBuffer
import java.nio.file.Files
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * GET and HEAD (RFC 4918 [section 9.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.4)), and the entity tags
 * that come with them ([section 8.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.6)).
 *
 * WebDAV hardly changes how GET works. What makes it matter here is that clients use the validators in the answer,
 * `ETag` and `Last-Modified`, to avoid overwriting what somebody else has saved in the meantime. How GET behaves with
 * byte ranges and conditions is plain HTTP, so those tests are not in this package but in `RangeTest` and
 * `PreconditionsTest`.
 *
 * What GET returns for a collection has no test here: section 9.4 lets a server answer whatever it likes. In kdav this
 * is a page for browsers, which `ListingTest` covers, or a mount document (RFC 4709).
 */
class GetTest {
    /**
     * [Section 9.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.4):
     *
     * > GET is defined as, "retrieve whatever information (in the form of an entity) is identified by the Request-URI"
     *
     * The file is written to the directory by the test and not by a PUT, because files that other programs have put
     * there must be served as well. The answer has to be a 200 with exactly the bytes of the file. Its `Content-Length`
     * lets a client show progress, and notice when the connection breaks before the end.
     */
    @Test
    fun `9_4 GET returns the entity`() = webDavTest {
        directory.resolve("a.txt").writeText("hello")
        val response = send("GET", "/a.txt")
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("hello", response.bodyAsText())
        assertEquals("5", response.headers["Content-Length"])
    }

    /**
     * [Section 9.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.4):
     *
     * > since the definition of HEAD is a GET without a response message body, the semantics of HEAD are unmodified
     * > when applied to collection resources.
     *
     * [RFC 9110 section 9.3.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-9.3.2):
     *
     * > The server SHOULD send the same header fields in response to a HEAD request as it would have sent if the
     * > request method had been GET.
     *
     * The same file is requested with both methods. HEAD must succeed, must not have a body, and must have the same
     * `Content-Length`, `Content-Type`, `ETag` and `Last-Modified`. Clients use HEAD to look at these without
     * downloading the file, so a value that differs from the one in GET would mislead them. Each header must also be
     * present: two headers that are both missing would be equal too.
     */
    @Test
    fun `9_4 HEAD is GET without a body`() = webDavTest {
        send("PUT", "/a.txt", "hello")
        val get = send("GET", "/a.txt")
        val head = send("HEAD", "/a.txt")
        assertEquals(HttpStatusCode.OK, head.status)
        assertEquals("", head.bodyAsText())
        for (name in listOf("Content-Length", "Content-Type", "ETag", "Last-Modified")) {
            assertNotNull(head.headers[name], name)
            assertEquals(get.headers[name], head.headers[name], name)
        }
    }

    /**
     * [Section 9.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.4):
     *
     * > since the definition of HEAD is a GET without a response message body, the semantics of HEAD are unmodified
     * > when applied to collection resources.
     *
     * Some clients use HEAD to find out whether a folder exists. The test compares the two for a collection, with and
     * without the slash at the end of its URL: they must have the same status and the same headers, and only GET has a
     * body. `Transfer-Encoding` is not compared, because it says how a body is sent, and HEAD sends none.
     */
    @Test
    fun `9_4 HEAD of a collection is GET without a body`() = webDavTest {
        send("MKCOL", "/c")
        for (path in listOf("/", "/c", "/c/")) {
            val (get, head) = listOf("GET", "HEAD").map { send(it, path) }
            assertEquals(HttpStatusCode.OK, get.status, path)
            assertEquals(get.status, head.status, path)
            val names = get.headers.names() - setOf("Date", "Transfer-Encoding")
            assertContains(names, "Content-Type")
            for (name in names) assertEquals(get.headers[name], head.headers[name], "$path $name")
            assertTrue(get.bodyAsText().isNotEmpty())
            assertEquals("", head.bodyAsText())
        }
    }

    /**
     * [Section 8.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.6):
     *
     * > Strong ETags are much more useful for authoring use cases than weak ETags
     *
     * [Section 8.8](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.8):
     *
     * > For any given URL, an "ETag" value MUST NOT be reused for different representations returned by GET.
     *
     * A strong entity tag is just a quoted string. A weak one has `W/` in front of it, and could not be used in
     * `If-Match`, which is what protects a client from overwriting the work of others. So the test requires the first
     * form, and then replaces the content and requires another tag.
     *
     * Both contents have the same length and are written right after each other. A tag made only of the size and the
     * time in seconds would be the same for both.
     */
    @Test
    fun `8_6 ETags are strong and change with the content`() = webDavTest {
        send("PUT", "/a", "one")
        val first = send("GET", "/a").headers["ETag"]!!
        assertTrue(Regex("\"[^\"]+\"").matches(first), first)
        send("PUT", "/a", "two")
        assertNotEquals(first, send("GET", "/a").headers["ETag"])
    }

    /**
     * [Section 8.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.6):
     *
     * > a WebDAV server SHOULD NOT change the ETag (or the Last-Modified time) for a resource that has an unchanged
     * > body and location. The ETag represents the state of the body or contents of the resource.
     *
     * A client that sees another tag has to assume that somebody else has changed the file, and will ask its user what
     * to do. Here nothing happens to the content: the file is looked at with PROPFIND, and then another program gives
     * it an extended attribute, which changes the time in the file system at which its metadata was changed (`ctime`),
     * but not the content or its modification time. The tag must still be the same.
     */
    @Test
    fun `8_6 the ETag does not change while the body is unchanged`() = webDavTest {
        send("PUT", "/a", "one")
        val etag = send("GET", "/a").headers["ETag"]
        send("PROPFIND", "/a")
        Files.setAttribute(directory.resolve("a"), "user:other", ByteBuffer.wrap("x".toByteArray()))
        assertEquals(etag, send("GET", "/a").headers["ETag"])
    }
}
