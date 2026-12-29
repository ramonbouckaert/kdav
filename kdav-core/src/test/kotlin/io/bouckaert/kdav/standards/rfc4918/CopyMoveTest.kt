package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.dav
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsText
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.time.Instant
import javax.xml.namespace.QName
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What COPY and MOVE have in common (RFC 4918 [section 9.8](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.8)
 * and [section 9.9](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.9)): the headers `Destination` and
 * `Overwrite`, what happens to a resource that is already at the destination, and the status codes.
 *
 * Every test goes through both methods. Where they differ, see [CopyTest] and [MoveTest]. The effect of locks is in
 * [WriteLockTest].
 */
class CopyMoveTest {
    /** Every test in this class is for both. */
    private val methods = listOf("COPY", "MOVE")

    /**
     * [Section 8.8](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.8):
     *
     * > servers must ensure that executing any operation that affects the URL namespace (such as COPY, MOVE, DELETE,
     * > PUT, or MKCOL) does preserve their semantics
     *
     * [Section 8.8](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.8):
     *
     * > For any given URL, the "Last-Modified" value MUST increment every time the representation returned upon GET
     * > changes
     *
     * The file at the destination gets other content through COPY or MOVE, and not through a PUT to its own URL. A
     * cache does not know that. It only knows the `ETag` and `Last-Modified` for this URL, so both must be new.
     *
     * The test sets the modification time of the old file to the future, which can happen when a clock was wrong.
     * Simply using the present time would make `Last-Modified` go back. The new file must have a time that is later
     * still.
     */
    @Test
    fun `8_8 the validators of the destination change with its content`() = webDavTest {
        for (method in methods) {
            send("PUT", "/a", "new")
            send("PUT", "/b", "old")
            val future = Instant.now().plusSeconds(1000)
            Files.setLastModifiedTime(directory.resolve("b"), FileTime.from(future))
            val etag = send("HEAD", "/b").headers["ETag"]
            transfer(method, "/a", "/b")
            assertNotEquals(etag, send("HEAD", "/b").headers["ETag"], method)
            assertTrue(Files.getLastModifiedTime(directory.resolve("b")).toInstant() > future, method)
        }
    }

    /**
     * [Section 9.8.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.8.2):
     *
     * > After a successful COPY invocation, all dead properties on the source resource SHOULD be duplicated on the
     * > destination resource.
     *
     * [Section 9.9.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.9.1):
     *
     * > Dead properties MUST be moved along with the resource.
     *
     * A file and a collection each get a `displayname` and a dead property. Both must be at the destination. For the
     * file, its media type and language must be there too:
     * [section 15.5](https://www.rfc-editor.org/rfc/rfc4918.html#section-15.5) and
     * [section 15.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-15.3) say that they SHOULD be preserved. The
     * content is a single byte that does not look like any type, and the name has no extension, so the server cannot
     * have guessed the type again.
     */
    @Test
    fun `9_8_2 and 9_9_1 properties go with the resource`() = webDavTest {
        val note = QName("urn:x", "note")
        for (method in methods) {
            send("PUT", "/a", byteArrayOf(1)) {
                headers["Content-Type"] = "text/x-a"
                headers["Content-Language"] = "mi"
            }
            send("MKCOL", "/c")
            for (path in listOf("/a", "/c/")) {
                proppatch(
                    path,
                    "<propertyupdate xmlns='DAV:'><set><prop><displayname>Name</displayname>" +
                        "<note xmlns='urn:x'>Note</note></prop></set></propertyupdate>",
                )
            }
            transfer(method, "/a", "/$method-a")
            transfer(method, "/c/", "/$method-c/")
            for (path in listOf("/$method-a", "/$method-c/")) {
                val result = propfind(path)
                assertEquals("Name", result.value(path, "displayname"), path)
                assertEquals("Note", result.properties(path)[note]?.textContent, path)
            }
            assertEquals("text/x-a", propfind("/$method-a").value("/$method-a", "getcontenttype"))
            assertEquals("mi", propfind("/$method-a").value("/$method-a", "getcontentlanguage"))
            send("DELETE", "/a")
            send("DELETE", "/c/")
        }
    }

    /**
     * [Section 9.8.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.8.4):
     *
     * > the membership of the destination collection after the successful COPY request MUST be the same membership as
     * > the source collection immediately before the COPY. Thus, merging the membership of the source and destination
     * > collections together in the destination is not a compliant behavior.
     *
     * [Section 9.9.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.9.3):
     *
     * > prior to performing the move, the server MUST perform a DELETE with "Depth: infinity" on the destination
     * > resource.
     *
     * This goes through all combinations of a file and a collection, as the source and as the destination. Both sides
     * have a member (if they are collections) and a dead property, with names that say where they came from.
     *
     * After the request, only what belongs to the source may be at the destination. No member of the old collection may
     * be left, and no property of the old resource. The type must be that of the source, even when a file takes the
     * place of a collection.
     */
    @Test
    fun `9_8_4 and 9_9_3 a replaced resource leaves nothing behind`() = webDavTest {
        for (method in methods) {
            for (destination in listOf("file", "collection")) {
                for (source in listOf("file", "collection")) {
                    val case = "$method $source to $destination"
                    for ((path, type) in listOf("/from" to source, "/to" to destination)) {
                        if (type == "file") send("PUT", path, path) else send("MKCOL", path)
                        send("PUT", "$path/in$path", "x")
                        val property = "<p-${path.drop(1)} xmlns=''/>"
                        proppatch(
                            path,
                            "<propertyupdate xmlns='DAV:'><set><prop>$property</prop></set></propertyupdate>",
                        )
                    }
                    assertEquals(204, transfer(method, "/from", "/to").status.value, case)

                    val href = if (source == "file") "/to" else "/to/"
                    val result = propfind("/to", "infinity")
                    val members = if (source == "file") emptyList() else listOf("/to/in/")
                    assertEquals(listOf(href), result.hrefs - members.toSet(), case)
                    val dead = result.properties(href).keys.filter { it.namespaceURI == "" }
                    assertEquals(listOf(QName("p-from")), dead, case)
                    if (source == "file") assertEquals("/from", text("/to"), case)
                    send("DELETE", "/from")
                    send("DELETE", "/to")
                }
            }
        }
    }

    /**
     * [Section 9.8.5](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.8.5):
     *
     * > 201 (Created) - The source resource was successfully copied. The COPY operation resulted in the creation of a
     * > new resource.
     *
     * [Section 9.8.5](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.8.5):
     *
     * > 204 (No Content) - The source resource was successfully copied to a preexisting destination resource.
     *
     * The same request is sent twice. The first time the destination is new, so the answer is 201, with the new URL in
     * `Location`. The second time there is something to replace, and it is 204.
     * [section 9.9.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.9.4) says the same about MOVE. So a client
     * that did not ask whether the destination exists can see afterwards that it has replaced something.
     */
    @Test
    fun `9_8_5 and 9_9_4 the status says whether the destination was mapped`() = webDavTest {
        for (method in methods) {
            send("PUT", "/a", "x")
            val created = transfer(method, "/a", "/new-$method")
            assertEquals(201, created.status.value)
            assertEquals("/new-$method", created.headers["Location"])
            send("PUT", "/a", "x")
            assertEquals(204, transfer(method, "/a", "/new-$method").status.value)
        }
    }

    /**
     * [Section 9.8.5](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.8.5):
     *
     * > 403 (Forbidden) - The operation is forbidden. A special case for COPY could be that the source and destination
     * > resources are the same resource.
     *
     * [Section 9.9.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.9.4):
     *
     * > this status code is recommended for use when the source and destination resources are the same.
     *
     * The first two cases are a file and a collection that would replace themselves. The other two are a member that
     * would replace the collection it is in, and a collection that would replace the root. In each of them the
     * destination would be deleted first, and the source would be gone before it could be transferred. So the test ends
     * by reading both files, which must still be there.
     */
    @Test
    fun `9_8_5 and 9_9_4 a resource cannot replace itself`() = webDavTest {
        send("PUT", "/a", "x")
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        for (method in methods) {
            assertEquals(403, transfer(method, "/a", "/a").status.value, method)
            assertEquals(403, transfer(method, "/c/", "/c/").status.value, method)
            assertEquals(403, transfer(method, "/c/a", "/c/").status.value, "$method to its own parent")
            assertEquals(403, transfer(method, "/c/", "/").status.value, "$method to the root")
        }
        assertEquals("x", text("/a"))
        assertEquals("x", text("/c/a"))
    }

    /**
     * [Section 9.8.5](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.8.5):
     *
     * > 409 (Conflict) - A resource cannot be created at the destination until one or more intermediate collections
     * > have been created. The server MUST NOT create those intermediate collections automatically.
     *
     * This is the same rule as for PUT and MKCOL.
     * [section 9.9.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.9.4) has it for MOVE. For MOVE it matters
     * as well that the source is still there after the failure.
     */
    @Test
    fun `9_8_5 and 9_9_4 missing parents are a conflict and are not created`() = webDavTest {
        send("PUT", "/a", "x")
        for (method in methods) {
            assertEquals(409, transfer(method, "/a", "/no/b").status.value, method)
            assertFalse(isMapped("/no"))
        }
        assertEquals("x", text("/a"))
    }

    /**
     * [Section 9.9.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.9.3):
     *
     * > prior to performing the move, the server MUST perform a DELETE with "Depth: infinity" on the destination
     * > resource.
     *
     * [Section 9.8.5](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.8.5):
     *
     * > 207 (Multi-Status) - Multiple resources were to be affected by the COPY, but errors on some of them prevented
     * > the operation from taking place. Specific error messages, together with the most appropriate of the source and
     * > destination URLs, appear in the body
     *
     * The destination is a collection with a file, two levels down, that cannot be deleted because its directory is
     * read-only. So the collection cannot be removed to make room. The answer must name exactly that file, which is a
     * URL in the destination and not in the source. The source must be untouched.
     */
    @Test
    fun `9_8_4 and 9_9_3 if the destination cannot be deleted nothing is transferred`() = webDavTest {
        send("PUT", "/a", "x")
        send("MKCOL", "/c")
        send("PUT", "/c/stuck", "x")
        send("MKCOL", "/c/d")
        send("PUT", "/c/d/stuck", "x")
        directory.resolve("c/d").toFile().setWritable(false)
        for (method in methods) {
            val result = multiStatus(transfer(method, "/a", "/c/"))
            assertEquals(listOf("/c/d/stuck"), result.hrefs, method)
            assertEquals("HTTP/1.1 403 Forbidden", result.status("/c/d/stuck"), method)
            assertEquals("x", text("/a"), method)
            assertEquals("x", text("/c/d/stuck"), method)
        }
    }

    /**
     * [Section 9.8](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.8):
     *
     * > The Destination header MUST be present.
     *
     * [Section 10.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.3):
     *
     * > Destination = "Destination" ":" Simple-ref
     *
     * [Section 10.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.3):
     *
     * > If the Destination value is too long or otherwise unacceptable, the server SHOULD return 400 (Bad Request)
     *
     * First there is no header at all. Then come values that are not a `Simple-ref`, which is a complete URI or an
     * absolute path ([section 8.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.3)): a relative path, an empty
     * value, one with a fragment, a host without a scheme, a broken escape, dot segments, a URI that is not a URL, and
     * a space that is not escaped. Any guess at what was meant could put the file in the wrong place, or overwrite
     * something.
     */
    @Test
    fun `10_3 Destination is required and must be a valid reference`() = webDavTest {
        send("PUT", "/a", "x")
        for (method in methods) {
            assertEquals(400, send(method, "/a").status.value, method)
            for (invalid in listOf("b", "", "/b#c", "//host/b", "/%zz", "/x/../b", "mailto:a@b", "/a b")) {
                assertEquals(400, transfer(method, "/a", invalid).status.value, "$method $invalid")
            }
        }
        assertEquals("x", text("/a"))
    }

    /**
     * [Section 8.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.3):
     *
     * > Simple-ref = absolute-URI | ( path-absolute \[ "?" query \] )
     *
     * RFC 2518, the version before, allowed only complete URIs, and most clients still send those. The third URL has
     * `https`, the host in capitals and the port that is the default for `https`, although the server itself only knows
     * `http`. That is what a client sends if a proxy in front of the server takes care of TLS. All three mean the same
     * place.
     *
     * The library is mounted at `/dav` here, and the name has a space and an accent. So the test also shows that the
     * prefix is taken off and the escapes are undone before the name reaches the disk.
     */
    @Test
    fun `10_3 Destination can be an absolute URI or an absolute path`() = webDavTest("/dav") {
        val path = "/dav/b%20%C3%A9"
        for (method in methods) {
            for (destination in listOf(path, "http://localhost$path", "https://LOCALHOST:443$path")) {
                send("PUT", "/dav/a", "x")
                assertEquals(201, transfer(method, "/dav/a", destination).status.value, "$method $destination")
                assertEquals("x", directory.resolve("b é").readText())
                send("DELETE", path)
            }
        }
    }

    /**
     * [Section 10.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.3):
     *
     * > it may name a different server (or different port or scheme). If the source server cannot attempt a copy to the
     * > remote server, it MUST fail the request.
     *
     * [Section 9.8.5](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.8.5):
     *
     * > 502 (Bad Gateway) - This may occur when the destination is on another server, repository, or URL namespace.
     *
     * The destinations are on another host, on another port, and outside `/dav` on the same server, where another
     * application may be in charge. A server that looked only at the path would copy the file to a place of its own,
     * and tell the client that it is on the other server.
     */
    @Test
    fun `9_8_5 and 9_9_4 a destination outside the server is a bad gateway`() = webDavTest("/dav") {
        send("PUT", "/dav/a", "x")
        for (method in methods) {
            for (elsewhere in listOf(
                "http://example.com/dav/b", "http://localhost:81/dav/b", "ftp://localhost/dav/b", "/other/b", "/",
            )) {
                assertEquals(502, transfer(method, "/dav/a", elsewhere).status.value, "$method $elsewhere")
            }
        }
        assertEquals("x", text("/dav/a"))
    }

    /**
     * [Section 10.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.6):
     *
     * > A value of "F" states that the server must not perform the COPY or MOVE operation if the destination URL does
     * > map to a resource.
     *
     * [Section 10.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.6):
     *
     * > If a COPY or MOVE is not performed due to the value of the Overwrite header, the method MUST fail with a 412
     * > (Precondition Failed) status code.
     *
     * A file and an empty collection are protected in the same way, and must still be there after the 412. When there
     * is nothing at the destination, the header must not get in the way.
     */
    @Test
    fun `10_6 Overwrite F protects a mapped destination`() = webDavTest {
        for (method in methods) {
            send("PUT", "/a", "a")
            send("PUT", "/b", "b")
            send("MKCOL", "/c")
            for (destination in listOf("/b", "/c/")) {
                assertEquals(412, transfer(method, "/a", destination, "Overwrite" to "F").status.value)
            }
            assertEquals("b", text("/b"))
            assertTrue(isMapped("/c/"))
            assertEquals(201, transfer(method, "/a", "/new-$method", "Overwrite" to "F").status.value)
        }
    }

    /**
     * [Section 10.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.6):
     *
     * > If the overwrite header is not included in a COPY or MOVE request, then the resource MUST treat the request as
     * > if it has an overwrite header of value "T".
     *
     * The request is sent without the header and with `T`, and both must replace the file. It may seem unsafe as a
     * default, but clients rely on it.
     */
    @Test
    fun `10_6 Overwrite T is the default`() = webDavTest {
        for (method in methods) {
            for (headers in listOf(emptyArray(), arrayOf("Overwrite" to "T"))) {
                send("PUT", "/a", "a")
                send("PUT", "/b", "b")
                assertEquals(204, transfer(method, "/a", "/b", *headers).status.value)
                assertEquals("a", text("/b"))
            }
        }
    }

    /**
     * [RFC 9110 section 15.5.5](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.5.5):
     *
     * > the origin server did not find a current representation for the target resource
     *
     * The source is checked before anything happens to the destination. If the server deleted the destination first, a
     * mistake in the source would lose a file. So the test makes sure that the file at the destination still has its
     * content.
     */
    @Test
    fun `9_8 and 9_9 an unmapped source is not found`() = webDavTest {
        send("PUT", "/b", "b")
        for (method in methods) {
            assertEquals(404, transfer(method, "/a", "/b").status.value, method)
        }
        assertEquals("b", send("GET", "/b").bodyAsText())
        assertNull(propfind("/b").properties("/b")[dav("displayname")])
    }
}
