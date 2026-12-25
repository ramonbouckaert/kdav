package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.webDavTest
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * MOVE (RFC 4918 [section 9.9](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.9)), which renames a resource or
 * puts it into another collection.
 *
 * [CopyMoveTest] has what is the same for COPY.
 */
class MoveTest {
    /**
     * [Section 8.8](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.8):
     *
     * > For any given URL, the "Last-Modified" value MUST increment every time the representation returned upon GET
     * > changes (within the limits of timestamp resolution).
     *
     * [Section 8.8](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.8):
     *
     * > these considerations also apply to specific use cases, such as using PUT to create a new resource at a URL that
     * > has been mapped before, but has been deleted since then.
     *
     * `/b` is deleted, and later an older file is moved there. For the URL, `Last-Modified` would have to be later than
     * it was for the deleted file. But that file is gone, and with it the only record of its time.
     *
     * When the MOVE itself replaces the old file, kdav can compare the two: [CopyMoveTest] has that case.
     */
    @Ignore(
        "A moved file keeps its modification time, so Last-Modified goes back if the file is older than the one that " +
            "was at this URL before. To prevent that, kdav would have to remember the times of deleted files, but it " +
            "keeps no record of them. Giving the file a new time instead would lose the time when it was really last " +
            "changed. The ETag is new in any case, so a cache that compares it still notices the other file.",
    )
    @Test
    fun `8_8 Last-Modified increases when an older file takes over a URL`() = webDavTest {
        val now = Instant.now()
        for ((path, age) in listOf("a" to 100L, "b" to 0L)) {
            send("PUT", "/$path", path)
            Files.setLastModifiedTime(directory.resolve(path), FileTime.from(now.minusSeconds(age)))
        }
        val before = propfind("/b").value("/b", "getlastmodified")!!
        send("DELETE", "/b")
        transfer("MOVE", "/a", "/b")
        val (old, new) = listOf(before, propfind("/b").value("/b", "getlastmodified")!!).map {
            Instant.from(RFC_1123_DATE_TIME.parse(it))
        }
        assertTrue(new > old)
    }

    /**
     * [Section 9.9](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.9):
     *
     * > The MOVE operation on a non-collection resource is the logical equivalent of a copy (COPY), followed by
     * > consistency maintenance processing, followed by a delete of the source, where all three actions are performed
     * > in a single operation.
     *
     * The simplest case: a file gets a new name in the same collection.
     */
    @Test
    fun `9_9 the source is gone and the destination has its content`() = webDavTest {
        send("PUT", "/a", "x")
        assertEquals(201, transfer("MOVE", "/a", "/b").status.value)
        assertFalse(isMapped("/a"))
        assertEquals("x", text("/b"))
    }

    /**
     * [Section 9.9.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.9.1):
     *
     * > MOVE is frequently used by clients to rename a file without changing its parent collection, so it's not
     * > appropriate to reset all live properties that are set at resource creation. For example, the DAV:creationdate
     * > property value SHOULD remain the same after a MOVE.
     *
     * This is the opposite of COPY. The time is read from the disk, where it is exact, because the property has only
     * seconds and would hide a file that was copied and deleted.
     */
    @Test
    fun `9_9_1 creationdate is kept`() = webDavTest {
        send("PUT", "/a", "x")
        val created = Files.getAttribute(directory.resolve("a"), "creationTime")
        transfer("MOVE", "/a", "/b")
        assertEquals(created, Files.getAttribute(directory.resolve("b"), "creationTime"))
    }

    /**
     * [Section 9.9.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.9.2):
     *
     * > all resources identified by its internal member URLs are to be moved to locations relative to it, recursively
     * > through all levels of the collection hierarchy.
     *
     * The collection goes into another one and has two levels beneath it. The listing of the whole server afterwards
     * must have everything at the new place and nothing at the old.
     */
    @Test
    fun `9_9_2 a collection moves with everything in it`() = webDavTest {
        send("MKCOL", "/c")
        send("MKCOL", "/c/d")
        send("PUT", "/c/d/a", "x")
        send("MKCOL", "/other")
        assertEquals(201, transfer("MOVE", "/c/", "/other/c/").status.value)
        assertEquals(
            setOf("/", "/other/", "/other/c/", "/other/c/d/", "/other/c/d/a"),
            propfind("/", "infinity").hrefs.toSet(),
        )
        assertEquals("x", text("/other/c/d/a"))
    }

    /**
     * [Section 9.9.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.9.2):
     *
     * > The MOVE method on a collection MUST act as if a "Depth: infinity" header was used on it. A client MUST NOT
     * > submit a Depth header on a MOVE on a collection with any value but "infinity".
     *
     * As with DELETE, the RFC only says what clients must not do. kdav refuses the other values with 400, because
     * moving everything is not what such a client asked for. The allowed value has to work.
     */
    @Test
    fun `9_9_2 a collection accepts only Depth infinity`() = webDavTest {
        send("MKCOL", "/c")
        for (depth in listOf("0", "1")) {
            assertEquals(400, transfer("MOVE", "/c/", "/d/", "Depth" to depth).status.value, depth)
        }
        assertEquals(201, transfer("MOVE", "/c/", "/d/", "Depth" to "infinity").status.value)
    }

    /**
     * [Section 9.9.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.9.4):
     *
     * > 403 (Forbidden) - Among many possible reasons for forbidding a MOVE operation, this status code is recommended
     * > for use when the source and destination resources are the same.
     *
     * COPY can do this, but MOVE cannot: the collection would end up in a place that only exists inside of itself, and
     * nothing would lead there any more. It must still be where it was.
     */
    @Test
    fun `9_9_4 a collection cannot move into itself`() = webDavTest {
        send("MKCOL", "/c")
        assertEquals(403, transfer("MOVE", "/c/", "/c/d/").status.value)
        assertTrue(isMapped("/c/"))
    }

    /**
     * [Section 9.9.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.9.4):
     *
     * > 403 (Forbidden) - Among many possible reasons for forbidding a MOVE operation
     *
     * [Section 9.9](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.9):
     *
     * > all three actions are performed in a single operation.
     *
     * The source is in a read-only directory, so it cannot leave it. The destination is a new URL, then an existing
     * file, and then a collection with a member. The server has to find out that the source is stuck before it deletes
     * anything at the destination. Otherwise the client would be left with neither.
     */
    @Test
    fun `9_9_4 a source that cannot be removed is forbidden and the destination is kept`() = webDavTest {
        send("MKCOL", "/closed")
        send("PUT", "/closed/a", "a")
        send("MKCOL", "/c")
        send("PUT", "/c/b", "b")
        directory.resolve("closed").toFile().setWritable(false)
        for (destination in listOf("/new", "/c/b", "/c/")) {
            assertEquals(403, transfer("MOVE", "/closed/a", destination).status.value, destination)
        }
        assertEquals("a", text("/closed/a"))
        assertEquals("b", text("/c/b"))
    }
}
