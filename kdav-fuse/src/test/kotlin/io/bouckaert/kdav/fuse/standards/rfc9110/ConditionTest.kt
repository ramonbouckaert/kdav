package io.bouckaert.kdav.fuse.standards.rfc9110

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.TestServer
import io.bouckaert.kdav.fuse.assertFails
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.file.Failure
import java.nio.ByteBuffer
import java.nio.file.attribute.FileTime
import java.time.Instant
import kotlin.io.path.createDirectory
import kotlin.io.path.readText
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Requests that depend on the version of a file (RFC 9110 sections 8.8 and 13). */
class ConditionTest {
    /**
     * [Section 8.8.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.8.1):
     *
     * > In contrast, a "weak validator" is representation metadata that might not change for every change to the
     * > representation data. ... Weak validators are only usable when the client does not require exact equality with
     * > previously obtained representation data, such as when validating a cache entry or limiting a web traversal to
     * > recent changes.
     *
     * The client always needs exactly the same bytes. A weak ETag must be as if there were none, wherever it comes
     * from: a PROPFIND, a new file, or a part of one. The `w` is only a sign for that in upper case, and only at the
     * start.
     */
    @Test
    fun `8_8_1 a weak ETag does not stand for a version`() {
        for ((etag, isStrong) in listOf("W/\"a\"" to false, "\"a\"" to true, "\"W/a\"" to true, "\"\"" to true)) {
            val expected = etag.takeIf { isStrong }
            FakeServer.answering {
                when (it.method) {
                    "PROPFIND" -> FakeServer.found("/a", "<getetag>$etag</getetag>")
                    "GET" -> "HTTP/1.1 206 Partial Content\nContent-Range: bytes 0-0/1\nContent-Length: 1\n" +
                        "ETag: $etag\n\na"
                    else -> FakeServer.empty(201, "ETag: $etag")
                }
            }.use {
                val client = WebDavClient(it.url)
                assertEquals(expected, client.find("/a").etag)
                assertEquals(expected, client.create("/a").etag)
                assertEquals(expected, client.read("/a", null, 0, ByteBuffer.allocate(1)).etag)
            }
        }
    }

    /**
     * [Section 13.1.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.1):
     *
     * > A client MAY send an If-Match header field in a GET request to indicate that it would prefer a 412
     * > (Precondition Failed) response if the selected representation does not match. However, this is only useful in
     * > range requests (Section 14) for completing a previously received partial representation when there is no desire
     * > for a new representation.
     *
     * That is what happens here: a program has read the start of a file, and then another computer replaces it. The
     * program must not get the rest of the new one.
     */
    @Test
    fun `13_1_1 the rest of a file has to be from the same version`() = TestServer().use {
        val file = it.directory.resolve("a").apply { writeText("old content") }
        it.client().use { client ->
            val memory = ByteBuffer.allocate(3)
            val etag = client.read("/a", null, 0, memory).etag
            assertEquals("old", String(memory.array()))
            file.writeText("another content")
            assertFails(Failure.Stale) { client.read("/a", etag, 3, memory) }
            assertEquals("old", String(memory.array()))
        }
    }

    /**
     * [Section 13.1.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.2):
     *
     * > If-None-Match can also be used with a value of "\*" to prevent an unsafe request method (e.g., PUT) from
     * > inadvertently modifying an existing representation of the target resource when the client believes that the
     * > resource does not have a current representation
     *
     * Two computers create the same file. The second one must not delete what the first one has already written.
     */
    @Test
    fun `13_1_2 a new file never replaces another one`() {
        FakeServer.agreeing().use {
            WebDavClient(it.url).create("/a")
            assertEquals("*", it.requests.single()["If-None-Match"])
        }
        TestServer().use {
            val file = it.directory.resolve("a").apply { writeText("from another computer") }
            assertFails(Failure.Stale) { it.client().create("/a") }
            assertEquals("from another computer", file.readText())
        }
    }

    /**
     * [Section 13.1.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.4):
     *
     * > This field accomplishes the same purpose as If-Match for cases where the user agent does not have an entity tag
     * > for the representation.
     *
     * Folders have none. The client may delete a folder only if it is empty, and WebDAV cannot say that. So it looks
     * into the folder first, and then the folder must not have changed. Here, another computer puts a file in it in
     * between.
     */
    @Test
    fun `13_1_4 a folder is only deleted if it has not changed`() = TestServer().use {
        val folder = it.directory.resolve("a").createDirectory()
        folder.setLastModifiedTime(FileTime.from(Instant.parse("2026-01-01T00:00:00Z")))
        it.client().use { client ->
            val modified = client.find("/a").modified
            val file = folder.resolve("b").apply { writeText("from another computer") }
            assertFails(Failure.Stale) { client.deleteFolder("/a", modified) }
            assertEquals("from another computer", file.readText())
            client.deleteFolder("/a", client.find("/a").modified)
            assertNull(it.directory.toFile().list()?.find { name -> name == "a" })
        }
    }
}
