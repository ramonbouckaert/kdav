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

class MoveTest {
    @Ignore("D-4918-3: a moved file keeps its modification time")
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

    @Test
    fun `9_9 the source is gone and the destination has its content`() = webDavTest {
        send("PUT", "/a", "x")
        assertEquals(201, transfer("MOVE", "/a", "/b").status.value)
        assertFalse(isMapped("/a"))
        assertEquals("x", text("/b"))
    }

    @Test
    fun `9_9_1 creationdate is kept`() = webDavTest {
        send("PUT", "/a", "x")
        val created = Files.getAttribute(directory.resolve("a"), "creationTime")
        transfer("MOVE", "/a", "/b")
        assertEquals(created, Files.getAttribute(directory.resolve("b"), "creationTime"))
    }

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

    @Test
    fun `9_9_2 a collection accepts only Depth infinity`() = webDavTest {
        send("MKCOL", "/c")
        for (depth in listOf("0", "1")) {
            assertEquals(400, transfer("MOVE", "/c/", "/d/", "Depth" to depth).status.value, depth)
        }
        assertEquals(201, transfer("MOVE", "/c/", "/d/", "Depth" to "infinity").status.value)
    }

    @Test
    fun `9_9_4 a collection cannot move into itself`() = webDavTest {
        send("MKCOL", "/c")
        assertEquals(403, transfer("MOVE", "/c/", "/c/d/").status.value)
        assertTrue(isMapped("/c/"))
    }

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
