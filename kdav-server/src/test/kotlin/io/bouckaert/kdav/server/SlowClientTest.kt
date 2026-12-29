package io.bouckaert.kdav.server

import io.bouckaert.kdav.storage.zfs.ZfsStore
import io.bouckaert.kdav.testRoot
import kotlinx.coroutines.runBlocking
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import kotlin.io.path.writeBytes
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Clients that take a while to read what the server sends, because of a slow connection or a paused player. */
class SlowClientTest {
    private val directory = Files.createTempDirectory(testRoot, "slow-")
    private val server = server(ZfsStore(directory), authentication = null, "127.0.0.1", port = 0).start()
    private val port = runBlocking { server.engine.resolvedConnectors().single().port }

    init {
        directory.resolve("big").writeBytes(ByteArray(SIZE) { 'a'.code.toByte() })
    }

    @AfterTest
    fun tearDown() {
        server.stop(gracePeriodMillis = 0, timeoutMillis = 0)
        directory.toFile().deleteRecursively()
    }

    /** Sends a request on a new connection, without reading the answer. That must not take long to come. */
    private fun send(line: String, vararg headers: String, body: String = ""): Socket {
        val socket = Socket()
        socket.receiveBufferSize = 16 * 1024 // so that not much more than this is under way
        socket.soTimeout = 5_000
        socket.connect(InetSocketAddress("127.0.0.1", port))
        val head = listOf("$line HTTP/1.1", "Host: localhost", "Connection: close", "Content-Length: ${body.length}")
        socket.getOutputStream().write(((head + headers).joinToString("\r\n") + "\r\n\r\n" + body).toByteArray())
        return socket
    }

    private fun InputStream.readLine(): String =
        generateSequence { read().takeIf { it >= 0 && it != '\n'.code }?.toChar() }.joinToString("").trimEnd()

    /** Reads the start of an answer, and returns its status. */
    private fun InputStream.readHead(): Int {
        val status = readLine().split(' ')[1].toInt()
        while (readLine().isNotEmpty()) continue
        return status
    }

    @Test
    fun `downloads do not hold up others`() = assertNobodyWaitsFor("GET /big")

    @Test
    fun `downloads of a part do not hold up others`() = assertNobodyWaitsFor("GET /big", "Range: bytes=1-")

    /** Checks that others get their answers while many clients do not read the answer to this request. */
    private fun assertNobodyWaitsFor(line: String, vararg headers: String) {
        // More than the 64 threads that Kotlin and Ktor each have for what has to wait.
        val slow = List(70) { send(line, *headers) }
        try {
            for (socket in slow) assertContains(200..206, socket.getInputStream().readHead())
            for ((request, status) in listOf("PROPFIND /" to 207, "GET /" to 200, "GET /big" to 200)) {
                send(request, "Depth: 1").use { socket ->
                    assertEquals(status, socket.getInputStream().readHead(), request)
                    assertTrue(socket.getInputStream().readAllBytes().isNotEmpty(), request)
                }
            }
        } finally {
            slow.forEach { it.close() }
        }
    }

    /** Ktor would close the connection after ten seconds. */
    @Test
    fun `a download can be paused`() = send("GET /big").use { socket ->
        assertEquals(200, socket.getInputStream().readHead())
        Thread.sleep(12_000)
        assertEquals(SIZE, socket.getInputStream().readAllBytes().size)
    }

    @Test
    fun `a download of a file that is overwritten is cut off`() = send("GET /big").use { socket ->
        assertEquals(200, socket.getInputStream().readHead())
        // Of the same length, because kdav also notices if the file ends too early.
        send("PUT /big", body = "b".repeat(SIZE)).use { assertEquals(204, it.getInputStream().readHead()) }
        val content = socket.getInputStream().readAllBytes()
        assertTrue(content.all { it == 'a'.code.toByte() }, "The old content is mixed with the new")
        assertTrue(content.size < SIZE, "Everything was sent")
    }

    private companion object {
        /** Much more than the server and Linux keep for a client that does not read. */
        const val SIZE = 32 * 1024 * 1024
    }
}
