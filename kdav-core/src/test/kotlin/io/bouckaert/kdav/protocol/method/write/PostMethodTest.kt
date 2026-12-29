package io.bouckaert.kdav.protocol.method.write

import io.bouckaert.kdav.webDavTest
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLPathPart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.util.UUID
import kotlin.io.path.createDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.setLastModifiedTime
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** kdav's own choices in POST. RFC conformance is tested in `standards`. */
class PostMethodTest {
    @Test
    fun `POST tidies up the name that the client suggests`() = webDavTest {
        val long = "\uD83D\uDE00".repeat(100)
        val expected = mapOf(
            "a%2Fb/../c%00d%0A" to "a-b-..-c-d-",
            " .hidden. " to "hidden",
            ".zfs" to "zfs",
            ".kdav-upload-x" to "kdav-upload-x",
            "100% done" to "100% done", // not encoded properly
            long.encodeURLPathPart() + ".jpeg" to long.take(48 * 2) + ".jpeg",
        )
        for ((slug, name) in expected) {
            assertEquals(HttpStatusCode.Created, send("POST", "/", "x") { headers["Slug"] = slug }.status, slug)
            assertEquals("x", directory.resolve(name).readText(), slug)
        }
        for (slug in listOf("", "%20", "..", null)) {
            val response = send("POST", "/", "x") { if (slug != null) headers["Slug"] = slug }
            UUID.fromString(response.headers["Location"]!!.removePrefix("/"))
        }
    }

    @Test
    fun `POST adds a number to a name that is taken`() = webDavTest {
        send("MKCOL", "/a.txt")
        Files.createSymbolicLink(directory.resolve("a-2.txt"), Path.of("nowhere"))
        // At the same time, so that some of them race for the same name.
        val locations = coroutineScope {
            (3..120).map { async { send("POST", "/", "$it") { headers["Slug"] = "a.txt" }.headers["Location"]!! } }
                .awaitAll()
        }
        assertEquals((3..120).map { "$it" }, locations.map { text(it) })
        val numbered = locations.filter { Regex("/a-\\d{1,2}\\.txt").matches(it) }
        assertEquals((3..99).map { "/a-$it.txt" }.toSet(), numbered.toSet())
        assertTrue((locations - numbered.toSet()).all { Regex("/a-[0-9a-f-]{36}\\.txt").matches(it) }, "$locations")
    }

    @Test
    fun `POST works only on collections`() = webDavTest {
        send("PUT", "/a", "x")
        val response = send("POST", "/a", "y")
        assertEquals(HttpStatusCode.MethodNotAllowed, response.status)
        assertFalse("POST" in response.headers["Allow"]!!.split(", "))
        assertEquals("x", text("/a"))
        assertEquals(404, status("POST", "/unmapped/", body = "y"))
        assertContains(send("OPTIONS", "/").headers["Allow"]!!.split(", "), "POST")
    }

    @Test
    fun `POST can have a condition on the time of the collection`() = webDavTest {
        val folder = directory.resolve("c").createDirectory()
        val time = Instant.parse("2026-12-29T10:00:00.123456789Z")
        for ((name, same, earlier) in listOf(
            Triple("If-Unmodified-Since", "Tue, 29 Dec 2026 10:00:00 GMT", "Tue, 29 Dec 2026 09:59:59 GMT"),
            Triple("X-KDAV-If-Unmodified-Since", "$time", "${time.minusNanos(1)}"),
        )) {
            folder.setLastModifiedTime(FileTime.from(time))
            assertEquals(412, status("POST", "/c/", name to earlier, body = "x"), name)
            assertEquals(201, status("POST", "/c/", name to same, body = "x"), name)
            assertEquals(412, status("POST", "/c/", name to same, body = "x"), "$name: there is a new member")
        }
        assertEquals(2, folder.listDirectoryEntries().size)
    }

    @Test
    fun `POST from another website's page is refused`() = webDavTest {
        val host = "Host" to "dav.example.com"
        for (origin in listOf("https://example.org", "null", "http://dav.example.com:8080", "http://example.com")) {
            assertEquals(403, status("POST", "/", host, "Origin" to origin, body = "x"), origin)
        }
        assertEquals(emptyList(), directory.listDirectoryEntries())
        // Its own page, perhaps through a proxy that handles HTTPS.
        for (origin in listOf("http://dav.example.com", "https://dav.example.com", "https://DAV.example.com:443")) {
            assertEquals(201, status("POST", "/", host, "Origin" to origin, body = "x"), origin)
        }
    }
}
