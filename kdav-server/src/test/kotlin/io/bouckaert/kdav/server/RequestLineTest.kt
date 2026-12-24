package io.bouckaert.kdav.server

import io.bouckaert.kdav.storage.zfs.ZfsStore
import kotlinx.coroutines.runBlocking
import java.net.Socket
import java.nio.file.Files
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/** Requests with a whole URL in the first line, which clients send to a proxy (RFC 9112 section 3.2.2). */
class RequestLineTest {
    private val directory = Files.createTempDirectory(testRoot, "lines-")
    private val server = server(ZfsStore(directory), authentication = null, "127.0.0.1", port = 0).start()
    private val port = runBlocking { server.engine.resolvedConnectors().single().port }

    @AfterTest
    fun tearDown() {
        server.stop(gracePeriodMillis = 0, timeoutMillis = 0)
        directory.toFile().deleteRecursively()
    }

    /** Returns the response's lines. */
    private fun send(line: String, vararg headers: String, body: String = ""): List<String> =
        Socket("127.0.0.1", port).use { socket ->
            val head = listOf("$line HTTP/1.1", "Connection: close", "Content-Length: ${body.length}") + headers
            socket.getOutputStream().write((head.joinToString("\r\n") + "\r\n\r\n" + body).toByteArray())
            socket.getInputStream().readBytes().decodeToString().split("\r\n")
        }

    private fun status(response: List<String>) = response.first().split(' ')[1].toInt()

    @Test
    fun `the path of the URL is what counts`() {
        directory.resolve("a b").writeText("content")
        for (url in listOf("http://example.com/a%20b", "HTTP://example.com:81/a%20b?x=http://y/", "https://[::1]/a%20b")) {
            val response = send("GET $url", "Host: example.com")
            assertEquals(200, status(response), url)
            assertEquals("content", response.last(), url)
        }
        assertEquals(201, status(send("PUT http://example.com/new", "Host: example.com", body = "x")))
        assertEquals("x", directory.resolve("new").readText())
    }

    @Test
    fun `a URL without a path is the root`() {
        for (url in listOf("http://example.com", "http://example.com/", "http://example.com?x")) {
            val response = send("PROPFIND $url", "Host: example.com", "Depth: 0")
            assertEquals(207, status(response), url)
            assertContains(response.last { it.isNotEmpty() && it != "0" }, "<D:href>/</D:href>")
        }
    }

    @Test
    fun `the host of the URL counts instead of the Host header`() {
        directory.resolve("a").writeText("x")
        val copy = "COPY http://example.com/a"
        assertEquals(201, status(send(copy, "Host: other", "Destination: http://example.com/b")))
        assertEquals(502, status(send(copy, "Host: other", "Destination: http://other/c")))
        assertEquals(listOf(true, false), listOf("b", "c").map { directory.resolve(it).exists() })
    }
}
