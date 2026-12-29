package io.bouckaert.kdav.fuse.client

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.TestServer
import io.bouckaert.kdav.fuse.UnusedPort
import io.bouckaert.kdav.fuse.readText
import java.io.IOException
import java.net.http.HttpTimeoutException
import java.nio.ByteBuffer
import java.time.Duration
import java.time.Instant
import java.time.InstantSource
import java.util.concurrent.SynchronousQueue
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What happens to requests when the server or the connection is not as good as it should be. */
class HttpTest {
    private val patience = Duration.ofMillis(300)
    private val file =
        "HTTP/1.1 206 Partial Content\nContent-Range: bytes 0-4/5\nContent-Length: 5\nETag: \"a\"\n\nhello"

    private fun FakeServer.client() = WebDavClient(url)

    /** For servers that are slow. On a busy computer, any other can be too slow for this as well. */
    private fun FakeServer.impatientClient() = WebDavClient(url, patience = patience)

    /** Closes the connection instead of an answer until the request [number], and then answers this [response]. */
    private fun answersOnlyThe(number: Int, response: String): FakeServer {
        var count = 0
        return FakeServer { _, output ->
            (++count >= number).also { if (it) output.write(FakeServer.text(response)) }
        }
    }

    @Test
    fun `what only reads is asked for again if the connection is lost`() {
        answersOnlyThe(3, file).use { assertEquals("hello", it.client().readText("/a")) }
        answersOnlyThe(5, file).use {
            assertFailsWith<IOException> { it.client().find("/a") }
            assertEquals(4, it.requests.size)
        }
    }

    @Test
    fun `nobody waits forever`() {
        val stalling = listOf(
            "",
            "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes 0-4/5\r\nContent-Length: 5\r\n\r\nhel",
            "HTTP/1.1 207 Multi-Status\r\nContent-Length: 1000\r\n\r\n<multistatus xmlns=\"DAV:\">",
        )
        for (start in stalling) {
            FakeServer { _, output ->
                output.write(start.toByteArray())
                Thread.sleep(2000)
                false
            }.use {
                val client = it.impatientClient()
                val e = assertFailsWith<IOException> {
                    if ("207" in start) client.find("/a") else client.readText("/a")
                }
                assertTrue(e is HttpTimeoutException || e.cause is HttpTimeoutException, "$e")
                assertEquals(1, it.requests.size)
            }
        }
    }

    @Test
    fun `a long list can take longer, as long as something arrives`() {
        FakeServer { _, output ->
            val start = "<multistatus xmlns=\"DAV:\">"
            val length = start.length + 10 * 10 + "</multistatus>".length
            output.write("HTTP/1.1 207 Multi-Status\r\nContent-Length: $length\r\n\r\n$start".toByteArray())
            repeat(10) {
                output.write("<b></b>   ".toByteArray())
                Thread.sleep(patience.toMillis() / 4)
            }
            output.write("</multistatus>".toByteArray())
            false
        }.use { assertEquals(emptyList(), buildList { it.impatientClient().list("/") { name, _ -> add(name) } }) }
    }

    @Test
    fun `a list that is cut off is not taken for all of it`() {
        FakeServer { _, output ->
            val start = "<multistatus xmlns=\"DAV:\">" + FakeServer.resource("/")
            output.write("HTTP/1.1 207 Multi-Status\r\nContent-Length: 1000\r\n\r\n$start".toByteArray())
            false
        }.use { assertFailsWith<IOException> { it.client().find("/a") } }
    }

    /** A server or a proxy that does not know ranges must not make a program read something else. */
    @Test
    fun `only the part that was asked for is taken`() {
        for (response in listOf(
            file.replace("bytes 0-4", "bytes 1-5"),
            file.replace("Content-Range", "Range"),
            "HTTP/1.1 200 OK\nContent-Length: 5\n\nhello",
            "HTTP/1.1 200 OK\nTransfer-Encoding: chunked\n\n0\r\n\r\n",
        )) {
            FakeServer.always(response).use { assertFailsWith<IOException>(response) { it.client().readText("/a") } }
        }
        FakeServer.always(file).use { assertFailsWith<IOException> { it.client().readText("/a", size = 4) } }
    }

    @Test
    fun `an empty file has no parts`() {
        FakeServer.always("HTTP/1.1 200 OK\nContent-Length: 0\n\n").use { assertEquals("", it.client().readText("/a")) }
        FakeServer.always("HTTP/1.1 416 Range Not Satisfiable\nContent-Length: 0\n\n").use {
            assertEquals("", it.client().readText("/a"))
        }
    }

    /** Whoever reads may already have used the memory for something else. */
    @Test
    fun `nothing is written to memory that was given back`() {
        val steps = SynchronousQueue<Int>()
        FakeServer { _, output ->
            output.write(FakeServer.text(file).dropLast(3).toByteArray())
            steps.take()
            output.write("llo".toByteArray())
            false
        }.use {
            val memory = ByteBuffer.allocate(5)
            val fetch = WebDavClient(it.url).startReading("/a", null, 0, memory)
            while (memory[1].toInt() == 0) Thread.sleep(5)
            val waiting = thread { assertNull(fetch.await()) }
            fetch.cancel()
            waiting.join()
            memory.array().fill(1)
            steps.put(1)
            Thread.sleep(100)
            assertContentEquals(ByteArray(5) { 1 }, memory.array())
        }
    }

    @Test
    fun `a failure in a part of the answer is one of the whole`() {
        fun answer(status: String) =
            FakeServer.multiStatus("<response><href>/a</href><status>HTTP/1.1 $status</status></response>")
        FakeServer.always(answer("423 Locked")).use {
            assertEquals(423, assertFailsWith<StatusException> { it.client().move("/a", "/b", isFolder = true) }.status)
        }
        FakeServer.always(answer("200 OK")).use {
            it.client().setExecutable("/a", true)
        }
        FakeServer.always(FakeServer.multiStatus()).use {
            assertFailsWith<IOException> { it.client().delete("/a") }
        }
    }

    @Test
    fun `an answer without what was asked for is as if there were nothing`() {
        FakeServer.always(FakeServer.multiStatus()).use {
            assertEquals(404, assertFailsWith<StatusException> { it.client().find("/a") }.status)
            assertNull(it.client().quota())
        }
    }

    @Test
    fun `the user is logged in when the server asks for it`() {
        TestServer(TestServer.authentication()).use { server ->
            fun client(password: String) = WebDavClient(server.url, Login("alice", password, isSecure = false))
            client("secret").use { client ->
                assertEquals(listOf("PROPFIND /", "PROPFIND /"), server.requestsOf { client.find("/") })
                // From then on, the login is there from the start.
                assertEquals(listOf("PROPFIND /"), server.requestsOf { client.find("/") })
                assertTrue(client.learnFeatures())
                client.create("/ä #1")
                assertEquals(0, client.find("/ä #1").size)
            }
            assertEquals(401, assertFailsWith<StatusException> { client("wrong").find("/") }.status)
            assertEquals(401, assertFailsWith<StatusException> { WebDavClient(server.url).find("/") }.status)
        }
    }

    @Test
    fun `a login that has become too old is renewed`() {
        var now = Instant.now()
        TestServer(TestServer.authentication(InstantSource { now })).use { server ->
            WebDavClient(server.url, Login("alice", "secret", isSecure = false)).use { client ->
                client.find("/")
                now += Duration.ofHours(2)
                assertEquals(listOf("PUT /a", "PUT /a"), server.requestsOf { client.create("/a") })
                assertEquals(listOf("PUT /b"), server.requestsOf { client.create("/b") })
            }
        }
    }

    @Test
    fun `a server that never accepts a login is not asked forever`() {
        val challenge = "Digest realm=\"a\", nonce=\"b\", qop=\"auth\", stale=true"
        val refusal = "HTTP/1.1 401 Unauthorized\nWWW-Authenticate: $challenge\nContent-Length: 0\n\n"
        FakeServer.always(refusal).use {
            val client = WebDavClient(it.url, Login("alice", "secret", isSecure = false))
            assertEquals(401, assertFailsWith<StatusException> { client.find("/") }.status)
            assertEquals(3, it.requests.size)
        }
    }

    @Test
    fun `a server that is not there is an error`() {
        UnusedPort().use { assertFailsWith<IOException> { WebDavClient(it.url).find("/") } }
    }
}
