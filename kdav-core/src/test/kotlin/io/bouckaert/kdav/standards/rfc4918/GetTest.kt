package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import java.nio.ByteBuffer
import java.nio.file.Files
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class GetTest {
    @Test
    fun `9_4 GET returns the entity`() = webDavTest {
        directory.resolve("a.txt").writeText("hello")
        val response = send("GET", "/a.txt")
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("hello", response.bodyAsText())
        assertEquals("5", response.headers["Content-Length"])
    }

    @Test
    fun `9_4 HEAD is GET without a body`() = webDavTest {
        send("PUT", "/a.txt", "hello")
        val get = send("GET", "/a.txt")
        val head = send("HEAD", "/a.txt")
        assertEquals(HttpStatusCode.OK, head.status)
        assertEquals("", head.bodyAsText())
        for (name in listOf("Content-Length", "Content-Type", "ETag", "Last-Modified")) {
            assertNotNull(head.headers[name], name)
            assertEquals(get.headers[name], head.headers[name], name)
        }
    }

    @Test
    fun `8_6 ETags are strong and change with the content`() = webDavTest {
        send("PUT", "/a", "one")
        val first = send("GET", "/a").headers["ETag"]!!
        assertTrue(Regex("\"[^\"]+\"").matches(first), first)
        send("PUT", "/a", "two")
        assertNotEquals(first, send("GET", "/a").headers["ETag"])
    }

    @Test
    fun `8_6 the ETag does not change while the body is unchanged`() = webDavTest {
        send("PUT", "/a", "one")
        val etag = send("GET", "/a").headers["ETag"]
        send("PROPFIND", "/a")
        Files.setAttribute(directory.resolve("a"), "user:other", ByteBuffer.wrap("x".toByteArray()))
        assertEquals(etag, send("GET", "/a").headers["ETag"])
    }
}
