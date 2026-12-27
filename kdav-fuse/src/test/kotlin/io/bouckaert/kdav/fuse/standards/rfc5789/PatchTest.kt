package io.bouckaert.kdav.fuse.standards.rfc5789

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.TestServer
import io.bouckaert.kdav.fuse.assertFails
import io.bouckaert.kdav.fuse.client.Place
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.file.Failure
import java.nio.ByteBuffer
import kotlin.io.path.appendText
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

/** PATCH (RFC 5789), by which the client changes a part of a file or adds something to its end. */
class PatchTest {
    private val content get() = ByteBuffer.wrap("XY".toByteArray())

    /**
     * [Section 2](https://www.rfc-editor.org/rfc/rfc5789.html#section-2):
     *
     * > The set of changes is represented in a format called a "patch document" identified by a media type.
     *
     * Without the type, the server could not know what to do with the bytes in the body. The type is the one whose name
     * the server has in its `DAV` header.
     */
    @Test
    fun `2 the type says what the body is`() = FakeServer.agreeing().use {
        WebDavClient(it.url).write("/a", Place.At(3), content, null)
        val request = it.requests.single()
        assertEquals("PATCH /a", "$request")
        assertEquals("application/x-sabredav-partialupdate", request["Content-Type"])
        assertEquals("bytes=3-", request["X-Update-Range"])
        assertEquals("XY", request.body)
    }

    /**
     * [Section 2](https://www.rfc-editor.org/rfc/rfc5789.html#section-2):
     *
     * > Clients using this kind of patch application SHOULD use a conditional request such that the request will fail
     * > if the resource has been updated since the client last accessed the resource. For example, the client can use a
     * > strong ETag \[RFC2616\] in an If-Match header on the PATCH request.
     *
     * That is for patches that only fit one version of a file. Bytes at a certain place fit every version, and on a
     * disk they are always written. But what the kernel has of the rest of the file is then no longer right, so the
     * client has to notice. For this it says which version it knows, and the request must fail if there is another.
     */
    @Test
    fun `2 a change is for the version that is known`() = TestServer().use {
        val file = it.directory.resolve("a").apply { writeText("12345") }
        it.client().use { client ->
            val known = client.find("/a").etag
            file.appendText("6")
            assertFails(Failure.Stale) { client.write("/a", Place.At(0), content, known) }
            assertEquals("123456", file.readText())
            client.write("/a", Place.At(0), content, client.find("/a").etag)
            assertEquals("XY3456", file.readText())
        }
    }

    /**
     * [Section 2](https://www.rfc-editor.org/rfc/rfc5789.html#section-2):
     *
     * > There are also cases where patch formats do not need to operate from a known base-point (e.g., appending text
     * > lines to log files, or non-colliding rows to database tables), in which case the same care in client requests
     * > is not needed.
     *
     * Two computers write to the same log. Both lines have to be in it, although neither knows of the other. The only
     * condition is that there still is a file.
     */
    @Test
    fun `2 what is added at the end fits every version`() = TestServer().use {
        val log = it.directory.resolve("log").apply { writeText("1") }
        it.client().use { client ->
            client.find("/log")
            log.appendText("2")
            client.write("/log", Place.End, content, null)
            assertEquals("12XY", log.readText())
            assertFails(Failure.Stale) { client.write("/other", Place.End, content, null) }
        }
    }

    /**
     * [Section 2](https://www.rfc-editor.org/rfc/rfc5789.html#section-2):
     *
     * > PATCH is neither safe nor idempotent as defined by \[RFC2616\], Section 9.1. A PATCH request can be issued in
     * > such a way as to be idempotent
     *
     * The connection is lost before the first answer, and nobody knows whether the server has done what it was asked
     * for. The same bytes at the same place can be sent again. At the end of the file, they could then be there twice.
     */
    @Test
    fun `2 a patch is only repeated if that makes no difference`() {
        for ((place, count) in listOf(Place.At(0) to 2, Place.End to 1)) {
            var isLost = true
            FakeServer { _, output ->
                if (!isLost) output.write(FakeServer.text(FakeServer.empty(204)))
                !isLost.also { isLost = false }
            }.use {
                runCatching { WebDavClient(it.url).write("/a", place, content, null) }
                assertEquals(count, it.requests.size, "$place")
            }
        }
    }
}
