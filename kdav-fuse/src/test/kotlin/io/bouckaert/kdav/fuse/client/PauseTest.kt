package io.bouckaert.kdav.fuse.client

import io.bouckaert.kdav.awaitUntil
import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.UnusedPort
import io.bouckaert.kdav.fuse.withHttpsServer
import io.ktor.server.netty.NettyApplicationEngine
import io.ktor.server.request.httpVersion
import io.ktor.utils.io.ExperimentalKtorApi
import java.io.IOException
import java.net.ConnectException
import java.net.URI
import java.net.http.HttpRequest
import java.net.http.HttpResponse.BodyHandlers
import java.nio.ByteBuffer
import java.time.Duration
import java.util.concurrent.ConcurrentSkipListSet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** What happens to requests when this computer goes to sleep, and after that. */
class PauseTest {
    private val found = FakeServer.found("/a", "<getcontentlength>5</getcontentlength>")

    /** Sends only this [start] of an answer, and nothing after that. */
    private fun stalling(start: String) = FakeServer { _, output ->
        output.write(start.replace("\n", "\r\n").toByteArray())
        Thread.sleep(TimeUnit.MINUTES.toMillis(1))
        false
    }

    private fun <T> inBackground(action: () -> T) = FutureTask(action).also { thread(isDaemon = true) { it.run() } }

    /** Why [action] fails if the computer goes to sleep while the server has only sent the [start] of its answer. */
    private fun failure(start: String = "", action: (WebDavClient) -> Unit): Throwable = stalling(start).use { server ->
        WebDavClient(server.url).use { client ->
            val waiting = inBackground { action(client) }
            awaitUntil { server.requests.isNotEmpty() }
            Thread.sleep(100) // until the start has arrived
            assertFalse(waiting.isDone)
            client.pause()
            // Without this, it would wait for a minute.
            assertFailsWith<ExecutionException> { waiting.get(5, TimeUnit.SECONDS) }.cause!!
        }
    }

    @Test
    fun `whoever waits for the server gets an error at once`() {
        val part = "HTTP/1.1 206 Partial Content\nContent-Range: bytes 0-4/5\nETag: \"a\"\nContent-Length: 5\n\nhel"
        val list = "HTTP/1.1 207 Multi-Status\nContent-Length: 1000\n\n<multistatus xmlns=\"DAV:\">"
        val memory = ByteBuffer.allocate(5)
        assertIs<PausedException>(failure { it.find("/a") })
        assertIs<PausedException>(failure { it.write("/a", Place.At(0), ByteBuffer.allocate(5), null) })
        assertIs<PausedException>(failure(part) { it.read("/a", null, 0, memory) })
        assertIs<IOException>(failure(list) { it.list("/") { _, _ -> } })
        assertIs<ExecutionException>(failure { it.startListing("/").get() })
        assertIs<ExecutionException>(failure(part) { it.startReading("/a", null, 0, memory).part.get() })
    }

    @OptIn(ExperimentalKtorApi::class)
    @Test
    fun `it does not matter which version of HTTP the server has`() {
        val versions = ConcurrentSkipListSet<String>()
        for (engine in listOf<NettyApplicationEngine.Configuration.() -> Unit>(
            { enableHttp3() }, { }, { enableHttp2 = false },
        )) {
            withHttpsServer(onCall = { versions += it.request.httpVersion }, engine = engine) { server ->
                val login = Login("alice", "secret", isSecure = true)
                WebDavClient(URI("https://localhost:${server.port}"), login).use { client ->
                    client.find("/")
                    val isAnswered = CountDownLatch(1)
                    server.requests.clear()
                    server.intercept = { null.also { isAnswered.await() } }
                    val waiting = inBackground { client.find("/") }
                    awaitUntil { server.requests.isNotEmpty() }
                    client.pause()
                    val e = assertFailsWith<ExecutionException> { waiting.get(5, TimeUnit.SECONDS) }
                    assertIs<PausedException>(e.cause)
                    isAnswered.countDown()
                    client.resume()
                    assertTrue(client.find("/").isFolder)
                }
            }
        }
        assertEquals<Set<String>>(setOf("HTTP/3", "HTTP/2", "HTTP/1.1"), versions)
    }

    /** The server may have done it, so it must not be done again, and nobody may think that it has not been done. */
    @Test
    fun `a request that can do harm the second time is not one that can be sent later`() {
        for (action in listOf<(WebDavClient) -> Unit>(
            { it.delete("/a") },
            { it.write("/a", Place.End, ByteBuffer.allocate(5), null) },
        )) {
            val e = failure(action = action)
            assertTrue(e is IOException && e !is PausedException, "$e")
        }
    }

    @Test
    fun `nothing is sent until the computer is awake, and then with another connection`() {
        FakeServer.always(found).use { server ->
            WebDavClient(server.url).use { client ->
                client.resume() // it is awake
                assertEquals(5, client.find("/a").size)
                repeat(2) { client.pause() }
                assertFailsWith<PausedException> { client.find("/a") }
                assertFailsWith<PausedException> { client.delete("/a") }
                assertIs<PausedException>(assertFailsWith<ExecutionException> { client.startQuota().get() }.cause)
                assertEquals(1, server.requests.size)
                repeat(2) { client.resume() }
                repeat(2) { assertEquals(5, client.find("/a").size) }
                assertEquals(2, server.connectionCount)
            }
        }
    }

    /** Nothing is at the port, until the [action] starts a server there. */
    private fun withoutNetwork(action: (UnusedPort) -> Unit) = UnusedPort().use(action)

    /** Wi-Fi takes a few seconds. What was not sent can be sent again, whatever it is. */
    @Test
    fun `after sleeping, requests wait for the network`() = withoutNetwork { port ->
        WebDavClient(port.url).use { client ->
            client.pause()
            client.resume()
            val waiting = listOf(inBackground { client.find("/a") }, inBackground { client.delete("/a") })
            Thread.sleep(1500) // longer than for any other request
            assertFalse(waiting.any { it.isDone })
            FakeServer(port.number) { request, output ->
                output.write(FakeServer.text(if (request.method == "DELETE") FakeServer.empty(204) else found))
                true
            }.use { server ->
                waiting.forEach { it.get(5, TimeUnit.SECONDS) }
                assertEquals(setOf("PROPFIND", "DELETE"), server.requests.map { it.method }.toSet())
                assertEquals(2, server.requests.size)
            }
        }
    }

    @Test
    fun `whoever waits for the network gets an error if the computer goes to sleep again`() = withoutNetwork { port ->
        WebDavClient(port.url).use { client ->
            client.pause()
            client.resume()
            val waiting = inBackground { client.delete("/a") }
            Thread.sleep(300)
            assertFalse(waiting.isDone)
            client.pause()
            val e = assertFailsWith<ExecutionException> { waiting.get(5, TimeUnit.SECONDS) }
            assertIs<PausedException>(e.cause)
        }
    }

    @Test
    fun `nobody waits for the network forever`() = withoutNetwork { port ->
        val now = AtomicLong()
        Http(login = null, isSecure = false, Duration.ofSeconds(5), now::get).use { http ->
            http.pause()
            http.resume()
            now.set(Duration.ofSeconds(29).toNanos())
            val waiting = inBackground {
                http.send(HttpRequest.newBuilder(port.url), BodyHandlers.discarding(), isRepeatable = true)
            }
            Thread.sleep(1500)
            assertFalse(waiting.isDone)
            now.set(Duration.ofSeconds(30).toNanos())
            val e = assertFailsWith<ExecutionException> { waiting.get(5, TimeUnit.SECONDS) }
            assertIs<ConnectException>(e.cause)
        }
    }
}
