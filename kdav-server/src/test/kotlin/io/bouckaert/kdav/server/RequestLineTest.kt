package io.bouckaert.kdav.server

import java.net.Socket
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/** Requests with a whole URL in the first line, which clients send to a proxy (RFC 9112 section 3.2.2). */
class RequestLineTest {
    /** Returns the response's lines. */
    private fun ServerTestScope.send(line: String, vararg headers: String, body: String = ""): List<String> =
        Socket("127.0.0.1", port).use { socket ->
            val head = listOf("$line HTTP/1.1", "Connection: close", "Content-Length: ${body.length}") + headers
            socket.getOutputStream().write((head.joinToString("\r\n") + "\r\n\r\n" + body).toByteArray())
            socket.getInputStream().readBytes().decodeToString().split("\r\n")
        }

    private fun status(response: List<String>) = response.first().split(' ')[1].toInt()

    @Test
    fun `the path of the URL is what counts`() = serverTest {
        directory.resolve("a b").writeText("content")
        for (url in listOf("http://localhost/a%20b", "HTTP://localhost:81/a%20b?x=http://y/", "https://[::1]/a%20b")) {
            val response = send("GET $url", "Host: localhost")
            assertEquals(200, status(response), url)
            assertEquals("content", response.last(), url)
        }
        assertEquals(201, status(send("PUT http://localhost/new", "Host: localhost", body = "x")))
        assertEquals("x", directory.resolve("new").readText())
    }

    @Test
    fun `a URL without a path is the root`() = serverTest {
        for (url in listOf("http://localhost", "http://localhost/", "http://localhost?x")) {
            val response = send("PROPFIND $url", "Host: localhost", "Depth: 0")
            assertEquals(207, status(response), url)
            assertContains(response.last { it.isNotEmpty() && it != "0" }, "<D:href>/</D:href>")
        }
    }

    @Test
    fun `the host of the URL counts instead of the Host header`() = serverTest {
        directory.resolve("a").writeText("x")
        val copy = "COPY http://localhost/a"
        assertEquals(201, status(send(copy, "Host: other", "Destination: http://localhost/b")))
        assertEquals(502, status(send(copy, "Host: other", "Destination: http://other/c")))
        assertEquals(listOf(true, false), listOf("b", "c").map { directory.resolve(it).exists() })
    }
}
