package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import java.time.Instant
import java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME
import kotlin.io.path.exists
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * PUT, which creates a file or replaces its content (RFC 4918
 * [section 9.7](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.7)).
 *
 * HTTP already defines PUT. WebDAV adds what has to happen with the collection that the file is in, and with the
 * properties that it already has. The effect of locks on PUT is in [WriteLockTest].
 */
class PutTest {
    /**
     * [Section 8.8](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.8):
     *
     * > For any given URL, the "Last-Modified" value MUST increment every time the representation returned upon GET
     * > changes (within the limits of timestamp resolution).
     *
     * Two uploads to the same URL say, with `X-OC-Mtime`, when the file was last changed on the client. The second one
     * has other content but an earlier time, as when somebody replaces a photo with an older one. According to the RFC,
     * `Last-Modified` would have to be later after it.
     *
     * A cache that goes by `ETag` still notices the change: `ModificationTimeTest` checks this.
     */
    @Ignore(
        "Files keep the modification time that a client gives them, so that it is the same on the server as on the " +
            "user's computer. If a file is replaced by an older one, its time goes back, and Last-Modified with it. " +
            "A cache that only compares dates can miss such a change. One that compares the ETag cannot, because " +
            "that is never the same for different content.",
    )
    @Test
    fun `8_8 Last-Modified increases whenever the content changes`() = webDavTest {
        val (old, new) = listOf("1700000000", "1600000000").map { time ->
            send("PUT", "/a", time) { headers["X-OC-Mtime"] = time }
            Instant.from(RFC_1123_DATE_TIME.parse(send("GET", "/a").headers["Last-Modified"]!!))
        }
        assertTrue(new > old)
    }

    /**
     * [RFC 9110 section 9.3.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-9.3.4):
     *
     * > If the target resource does not have a current representation and the PUT successfully creates one, then the
     * > origin server MUST inform the user agent by sending a 201 (Created) response.
     *
     * Nothing exists at the URL before. After the 201, GET has to return exactly what was sent.
     */
    @Test
    fun `9_7_1 PUT creates a resource`() = webDavTest {
        assertEquals(HttpStatusCode.Created, send("PUT", "/a", "hello").status)
        assertEquals("hello", send("GET", "/a").bodyAsText())
    }

    /**
     * [Section 9.7.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.7.1):
     *
     * > A PUT performed on an existing resource replaces the GET response entity of the resource.
     *
     * [RFC 9110 section 9.3.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-9.3.4):
     *
     * > the origin server MUST send either a 200 (OK) or a 204 (No Content) response to indicate successful completion
     * > of the request.
     *
     * The second content is shorter than the first. If the server wrote it over the old one without cutting off the
     * rest, the end of the first version would still be there.
     */
    @Test
    fun `9_7_1 PUT replaces the entity of an existing resource`() = webDavTest {
        send("PUT", "/a", "a longer first version")
        assertEquals(HttpStatusCode.NoContent, send("PUT", "/a", "short").status)
        assertEquals("short", send("GET", "/a").bodyAsText())
    }

    /**
     * [Section 9.7.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.7.1):
     *
     * > A PUT that would result in the creation of a resource without an appropriately scoped parent collection MUST
     * > fail with a 409 (Conflict).
     *
     * The collection in the URL does not exist. The test also looks in the directory, because the server must not
     * create the missing collection either: a mistake in a path would otherwise leave new folders behind.
     */
    @Test
    fun `9_7_1 PUT without a parent collection fails with 409`() = webDavTest {
        assertEquals(HttpStatusCode.Conflict, send("PUT", "/missing/a", "x").status)
        assertFalse(directory.resolve("missing").exists())
    }

    /**
     * [Section 5.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-5.2):
     *
     * > For all WebDAV-compliant resources A and B, identified by URLs "U" and "V", respectively, such that "V" is
     * > equal to "U/SEGMENT", A MUST be a collection that contains a mapping from "SEGMENT" to B.
     *
     * A file has no members, so nothing can be created beneath it. The parent exists this time but is of the wrong
     * kind, and that is the same conflict as when it does not exist: 409, as in section 9.7.1.
     */
    @Test
    fun `5_2 PUT beneath a non-collection fails`() = webDavTest {
        send("PUT", "/file", "x")
        assertEquals(HttpStatusCode.Conflict, send("PUT", "/file/a", "x").status)
    }

    /**
     * [Section 9.7.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.7.1):
     *
     * > A PUT request allows a client to indicate what media type an entity body has, and whether it should change if
     * > overwritten.
     *
     * The name `/a` has no extension, and the content is not an image. So a server that worked the type out for itself
     * could not arrive at `image/svg+xml`: it has to have stored what the client said. kdav does this in the extended
     * attribute `user.mime_type` of the file, where other programs look for it too.
     */
    @Test
    fun `9_7_1 the media type sent by the client is kept`() = webDavTest {
        send("PUT", "/a", "x") { headers["Content-Type"] = "image/svg+xml" }
        assertEquals("image/svg+xml", send("GET", "/a").headers["Content-Type"])
    }

    /**
     * [Section 9.7.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.7.1):
     *
     * > Properties defined on the resource may be recomputed during PUT processing but are not otherwise affected.
     *
     * The file has two properties that do not depend on its content: the language that came with the first upload, and
     * the time at which it was created. After a second PUT, without a language, both must be the same.
     *
     * This matters because a common way to save a file safely is to write a new one and rename it over the old. That
     * would lose both, along with the owner and the permissions.
     */
    @Test
    fun `9_7_1 PUT does not otherwise affect properties`() = webDavTest {
        send("PUT", "/a", "x") { headers["Content-Language"] = "de" }
        val before = propfind("/a").value("/a", "creationdate")
        send("PUT", "/a", "y")
        assertEquals("de", propfind("/a").value("/a", "getcontentlanguage"))
        assertEquals(before, propfind("/a").value("/a", "creationdate"))
    }

    /**
     * [Section 9.7.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.7.2):
     *
     * > A PUT request to an existing collection MAY be treated as an error (405 Method Not Allowed).
     *
     * [Section 9.7.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.7.2):
     *
     * > The MKCOL method is defined to create collections.
     *
     * kdav uses this permission. The collection is requested both with and without a slash at the end, because
     * [section 5.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-5.2) lets a client leave it out, and the answer
     * should not depend on that.
     */
    @Test
    fun `9_7_2 PUT to a collection may be refused with 405`() = webDavTest {
        send("MKCOL", "/c")
        for (path in listOf("/c", "/c/")) assertEquals(HttpStatusCode.MethodNotAllowed, send("PUT", path, "x").status)
    }
}
