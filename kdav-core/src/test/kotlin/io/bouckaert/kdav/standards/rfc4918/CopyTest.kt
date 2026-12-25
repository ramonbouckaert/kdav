package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.webDavTest
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * COPY (RFC 4918 [section 9.8](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.8)): what the copy has in common
 * with its source, and how collections are copied.
 *
 * [CopyMoveTest] has what is the same for MOVE. RFC 5842 changes COPY for files with several names, and that is tested
 * in `standards/rfc5842`.
 */
class CopyTest {
    /**
     * [Section 9.8.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.8.1):
     *
     * > Subsequent alterations to the destination resource will not modify the source resource. Subsequent alterations
     * > to the source resource will not modify the destination resource.
     *
     * After the copy, first one file is changed and then the other. Each time, the other one must keep its content.
     * This is not a matter of course on ZFS: kdav makes copies that share their blocks with the source until one of
     * them is changed (block cloning). A hard link would share them forever, and fail this test.
     */
    @Test
    fun `9_8_1 a copy and its source do not affect each other`() = webDavTest {
        send("PUT", "/a", "one")
        transfer("COPY", "/a", "/b")
        assertEquals("one", text("/b"))
        send("PUT", "/b", "two")
        assertEquals("one", text("/a"))
        send("PUT", "/a", "three")
        assertEquals("two", text("/b"))
    }

    /**
     * [Section 9.8.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.8.2):
     *
     * > When the destination is an unmapped URL, a COPY operation creates a new resource much like a PUT operation
     * > does. Live properties that are related to resource creation (such as DAV:creationdate) should have their values
     * > set accordingly.
     *
     * The times are read from the disk, because the property has only seconds, and both files are made within one.
     */
    @Test
    fun `9_8_2 creationdate is set as for a new resource`() = webDavTest {
        send("PUT", "/a", "x")
        transfer("COPY", "/a", "/b")
        val (source, copy) = listOf("a", "b").map {
            Files.getAttribute(directory.resolve(it), "creationTime") as FileTime
        }
        assertTrue(copy > source)
    }

    /**
     * [Section 9.8.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.8.3):
     *
     * > The COPY method on a collection without a Depth header MUST act as if a Depth header with value "infinity" was
     * > included.
     *
     * [Section 9.8.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.8.3):
     *
     * > all its internal member resources are to be copied to a location relative to it, recursively through all levels
     * > of the collection hierarchy.
     *
     * The collection has another one in it with a file. It is copied without `Depth` and with `infinity`, and both
     * times the file must be two levels down at the destination. The source must still be complete.
     */
    @Test
    fun `9_8_3 a collection is copied with everything in it by default`() = webDavTest {
        send("MKCOL", "/c")
        send("MKCOL", "/c/d")
        send("PUT", "/c/d/a", "x")
        for ((destination, headers) in mapOf("/1/" to emptyArray(), "/2/" to arrayOf("Depth" to "infinity"))) {
            assertEquals(201, transfer("COPY", "/c/", destination, *headers).status.value)
            assertEquals("x", text("${destination}d/a"))
        }
        assertEquals("x", text("/c/d/a"))
    }

    /**
     * [Section 9.8.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.8.3):
     *
     * > A COPY of "Depth: 0" only instructs that the collection and its properties, but not resources identified by its
     * > internal member URLs, are to be copied.
     *
     * The new collection must be empty, but have the `displayname` of the old one. So this is more than a MKCOL.
     */
    @Test
    fun `9_8_3 Depth 0 copies only the collection and its properties`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        proppatch(
            "/c/",
            "<propertyupdate xmlns='DAV:'><set><prop><displayname>C</displayname></prop></set></propertyupdate>",
        )
        assertEquals(201, transfer("COPY", "/c/", "/d/", "Depth" to "0").status.value)
        val copy = propfind("/d/", "1")
        assertEquals(listOf("/d/"), copy.hrefs)
        assertEquals("C", copy.value("/d/", "displayname"))
    }

    /**
     * [Section 9.8.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.8.3):
     *
     * > A client may submit a Depth header on a COPY on a collection with a value of "0" or "infinity".
     *
     * There is no meaning for 1. kdav answers 400 and creates nothing. Copying everything, or nothing, would surprise a
     * client that expects the direct members.
     */
    @Test
    fun `9_8_3 Depth 1 is not supported on a collection`() = webDavTest {
        send("MKCOL", "/c")
        assertEquals(400, transfer("COPY", "/c/", "/d/", "Depth" to "1").status.value)
        assertFalse(isMapped("/d/"))
    }

    /**
     * [Section 9.8.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.8.3):
     *
     * > Note that an infinite-depth COPY of /A/ into /A/B/ could lead to infinite recursion if not handled correctly.
     *
     * A simple program would find the new copy while it goes through the source, and copy that as well, without end.
     * The copy must have what was in the collection before the request.
     *
     * The second request replaces the first copy. The source has that copy in it by now, so the new one must have it
     * too: `/c/d/d/` is what `/c/d/` was. If the server deleted the destination before it had copied everything, this
     * would be missing.
     */
    @Test
    fun `9_8_3 a collection can be copied into itself`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        assertEquals(201, transfer("COPY", "/c/", "/c/d/").status.value)
        assertEquals(setOf("/c/", "/c/a", "/c/d/", "/c/d/a"), propfind("/c/", "infinity").hrefs.toSet())
        // The destination must end up with what the source had immediately before the request.
        assertEquals(204, transfer("COPY", "/c/", "/c/d/").status.value)
        assertEquals(
            setOf("/c/", "/c/a", "/c/d/", "/c/d/a", "/c/d/d/", "/c/d/d/a"),
            propfind("/c/", "infinity").hrefs.toSet(),
        )
    }

    /**
     * [Section 9.8.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.8.3):
     *
     * > After detecting an error, the COPY operation SHOULD try to finish as much of the original copy operation as
     * > possible
     *
     * [Section 9.8.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.8.3):
     *
     * > if an error occurs while copying an internal collection, the server MUST NOT copy any resources identified by
     * > members of this collection
     *
     * [Section 9.8.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.8.3):
     *
     * > the response MUST be a 207 (Multi-Status), and the URL of the resource causing the failure MUST appear with the
     * > specific error.
     *
     * A file and a collection in the source cannot be read. Both must be in the answer with 403. The file in the
     * unreadable collection must not be, because the client can work that out. The third file comes last in
     * alphabetical order, and has to be copied although the server has met two errors before it.
     */
    @Test
    fun `9_8_3 what cannot be copied is reported and the rest is copied`() = webDavTest {
        send("MKCOL", "/c")
        send("MKCOL", "/c/closed")
        send("PUT", "/c/closed/a", "x")
        send("PUT", "/c/secret", "x")
        send("PUT", "/c/z", "x")
        val unreadable = listOf("c/closed", "c/secret").map { directory.resolve(it).toFile() }
        unreadable.forEach { it.setReadable(false) }
        val result = multiStatus(transfer("COPY", "/c/", "/d/"))
        unreadable.forEach { it.setReadable(true) }

        assertEquals(setOf("/c/closed/", "/c/secret"), result.hrefs.toSet())
        for (href in result.hrefs) assertEquals("HTTP/1.1 403 Forbidden", result.status(href))
        assertEquals(setOf("/d/", "/d/z"), propfind("/d/", "infinity").hrefs.toSet())
    }
}
