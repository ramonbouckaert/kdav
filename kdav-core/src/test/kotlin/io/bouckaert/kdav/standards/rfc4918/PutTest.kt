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

class PutTest {
    @Ignore("D-4918-4: a file gets the modification time that the client gives it")
    @Test
    fun `8_8 Last-Modified increases whenever the content changes`() = webDavTest {
        val (old, new) = listOf("1700000000", "1600000000").map { time ->
            send("PUT", "/a", time) { headers["X-OC-Mtime"] = time }
            Instant.from(RFC_1123_DATE_TIME.parse(send("GET", "/a").headers["Last-Modified"]!!))
        }
        assertTrue(new > old)
    }

    @Test
    fun `9_7_1 PUT creates a resource`() = webDavTest {
        assertEquals(HttpStatusCode.Created, send("PUT", "/a", "hello").status)
        assertEquals("hello", send("GET", "/a").bodyAsText())
    }

    @Test
    fun `9_7_1 PUT replaces the entity of an existing resource`() = webDavTest {
        send("PUT", "/a", "a longer first version")
        assertEquals(HttpStatusCode.NoContent, send("PUT", "/a", "short").status)
        assertEquals("short", send("GET", "/a").bodyAsText())
    }

    @Test
    fun `9_7_1 PUT without a parent collection fails with 409`() = webDavTest {
        assertEquals(HttpStatusCode.Conflict, send("PUT", "/missing/a", "x").status)
        assertFalse(directory.resolve("missing").exists())
    }

    @Test
    fun `5_2 PUT beneath a non-collection fails`() = webDavTest {
        send("PUT", "/file", "x")
        assertEquals(HttpStatusCode.Conflict, send("PUT", "/file/a", "x").status)
    }

    @Test
    fun `9_7_1 the media type sent by the client is kept`() = webDavTest {
        send("PUT", "/a", "x") { headers["Content-Type"] = "image/svg+xml" }
        assertEquals("image/svg+xml", send("GET", "/a").headers["Content-Type"])
    }

    @Test
    fun `9_7_1 PUT does not otherwise affect properties`() = webDavTest {
        send("PUT", "/a", "x") { headers["Content-Language"] = "de" }
        val before = propfind("/a").value("/a", "creationdate")
        send("PUT", "/a", "y")
        assertEquals("de", propfind("/a").value("/a", "getcontentlanguage"))
        assertEquals(before, propfind("/a").value("/a", "creationdate"))
    }

    @Test
    fun `9_7_2 PUT to a collection may be refused with 405`() = webDavTest {
        send("MKCOL", "/c")
        for (path in listOf("/c", "/c/")) assertEquals(HttpStatusCode.MethodNotAllowed, send("PUT", path, "x").status)
    }
}
