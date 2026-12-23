package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.webDavTest
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CopyTest {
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

    @Test
    fun `9_8_2 creationdate is set as for a new resource`() = webDavTest {
        send("PUT", "/a", "x")
        transfer("COPY", "/a", "/b")
        val (source, copy) = listOf("a", "b").map {
            Files.getAttribute(directory.resolve(it), "creationTime") as FileTime
        }
        assertTrue(copy > source)
    }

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

    @Test
    fun `9_8_3 Depth 1 is not supported on a collection`() = webDavTest {
        send("MKCOL", "/c")
        assertEquals(400, transfer("COPY", "/c/", "/d/", "Depth" to "1").status.value)
        assertFalse(isMapped("/d/"))
    }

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
