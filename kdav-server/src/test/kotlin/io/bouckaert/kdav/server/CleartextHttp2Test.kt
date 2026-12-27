package io.bouckaert.kdav.server

import io.bouckaert.kdav.storage.zfs.ZfsStore
import io.netty.handler.codec.http2.Http2Error
import io.netty.handler.codec.http2.Http2FrameTypes
import kotlinx.coroutines.runBlocking
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse.BodyHandlers
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** HTTP/2 without TLS, which a proxy in front of kdav may use. */
class CleartextHttp2Test {
    private val directory = Files.createTempDirectory(testRoot, "http2-")
    private val server = server(ZfsStore(directory), authentication = null, "127.0.0.1", port = 0).start()
    private val port = runBlocking { server.engine.resolvedConnectors().single().port }

    @AfterTest
    fun tearDown() {
        server.stop(gracePeriodMillis = 0, timeoutMillis = 0)
        directory.toFile().deleteRecursively()
    }

    private fun connect(test: Http2Client.() -> Unit) = Http2Client(port).use(test)

    private fun uploads() = directory.listDirectoryEntries(".kdav-upload-*")

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Nothing happens" }
            Thread.sleep(20)
        }
    }

    @Test
    fun `clients can start with HTTP 2`() = connect {
        directory.resolve("a").writeText("content")
        headers(1, "GET", "/a", isLast = true)
        headers(3, "PROPFIND", "/", "depth" to "1", isLast = true)
        val (get, propfind) = response(1) to response(3)
        assertEquals(200 to "content", get.status to get.body)
        assertEquals(207, propfind.status)
        assertContains(propfind.body, "<D:href>/a</D:href>")
    }

    @Test
    fun `an upload can be larger than what the server takes at once`() = connect {
        val part = ByteArray(16 * 1024) { 'a'.code.toByte() }
        val parts = 200
        headers(1, "PUT", "/a")
        var window = 65_535
        repeat(parts) {
            while (window < part.size) {
                val frame = read(1)
                assertEquals(Http2FrameTypes.WINDOW_UPDATE, frame.type)
                window += frame.number
            }
            data(1, part, isLast = it == parts - 1)
            window -= part.size
        }
        assertEquals(201, response(1).status)
        assertEquals(parts.toLong() * part.size, directory.resolve("a").fileSize())
    }

    @Test
    fun `headers can follow an upload`() = connect {
        headers(1, "PUT", "/a")
        await { uploads().isNotEmpty() }
        data(1, "content".toByteArray())
        headers(1, method = null, path = null, "x-checksum" to "1", isLast = true)
        assertEquals(201, response(1).status)
        assertEquals("content", directory.resolve("a").readText())
    }

    /** Checks that nothing is left of an upload that ends like this. */
    private fun assertNothingStored(end: Http2Client.() -> Unit) = connect {
        headers(1, "PUT", "/a")
        await { uploads().isNotEmpty() }
        data(1, "cont".toByteArray())
        end()
        await { uploads().isEmpty() }
        assertFalse(directory.resolve("a").exists())
    }

    @Test
    fun `an upload is not stored if the connection is lost`() = assertNothingStored { close() }

    @Test
    fun `an upload is not stored if the client gives up`() {
        for (error in listOf(Http2Error.CANCEL, Http2Error.NO_ERROR)) {
            assertNothingStored { reset(1, error.code().toInt()) }
        }
    }

    /** Otherwise anybody could fill the memory of the server. */
    @Test
    fun `nothing more is accepted of a body that nobody reads`() = connect {
        headers(1, "PUT", "/a", authority = "example.com")
        repeat(3) { data(1, ByteArray(16 * 1024)) }
        val frames = generateSequence { read(1) }.takeWhile { it.type != Http2FrameTypes.RST_STREAM }.toList()
        assertEquals(421, frames.firstNotNullOf { it.status })
        assertEquals(1, frames.count { it.isLast })
        headers(3, "GET", "/", isLast = true)
        assertEquals(200, response(3).status)
    }

    @Test
    fun `the authority is the host`() = connect {
        directory.resolve("a").writeText("x")
        fun copy(stream: Int, authority: String?, vararg headers: Pair<String, String>): Int {
            headers(stream, "COPY", "/a", *headers, authority = authority, isLast = true)
            return response(stream).status
        }
        // Without a port, that is not the one kdav listens on.
        assertEquals(201, copy(1, "localhost", "destination" to "http://localhost/b"))
        assertEquals(502, copy(3, "localhost", "destination" to "http://localhost:$port/c"))
        assertEquals(204, copy(5, "localhost", "destination" to "http://localhost/b", "host" to "example.com"))
        assertEquals(421, copy(7, "example.com", "destination" to "http://localhost/c", "host" to "localhost"))
        assertEquals(421, copy(9, null, "destination" to "http://localhost/c", "host" to "example.com"))
        assertFalse(directory.resolve("c").exists())
        assertEquals(201, copy(11, null, "destination" to "/d")) // It does not have to be there.
    }

    /** Java offers to change to HTTP/2 with every request. */
    @Test
    fun `clients that offer HTTP 2 can stay with HTTP 1`() {
        val request = HttpRequest.newBuilder(URI("http://localhost:$port/a")).version(HttpClient.Version.HTTP_2)
            .PUT(BodyPublishers.ofString("content")).build()
        HttpClient.newHttpClient().use { client ->
            val response = client.send(request, BodyHandlers.discarding())
            assertEquals(201 to HttpClient.Version.HTTP_1_1, response.statusCode() to response.version())
        }
        assertEquals("content", directory.resolve("a").readText())
    }
}
