package io.bouckaert.kdav.protocol.response

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.storage.Member
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.testStore
import io.bouckaert.kdav.webDav
import io.bouckaert.kdav.webDavTest
import io.bouckaert.kdav.withTestDirectory
import io.ktor.client.request.prepareRequest
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpMethod
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.routing.routing
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

/** Answers about any number of resources. That short ones have a length is tested in `standards`. */
class MultiStatusTest {
    /** The folders that PROPFIND has looked into, except for the first one. */
    private var opened = 0

    /** A store that does [beforeSecond] before it looks into the second folder of the root. */
    private fun changed(store: ResourceStore, beforeSecond: suspend () -> Unit): ResourceStore =
        object : ResourceStore by store {
            override suspend fun members(path: ResourcePath): List<Member> {
                if (path.segments.isNotEmpty() && ++opened == 2) beforeSecond()
                return store.members(path)
            }
        }

    /** Two folders with [count] files in each, so that the first ones are sent before the second folder is opened. */
    private fun test(count: Int, beforeSecond: suspend () -> Unit, test: suspend WebDavTestScope.() -> Unit) =
        webDavTest(wrap = { store -> changed(store, beforeSecond) }) {
            for (name in listOf("a", "b")) fill(directory.resolve(name), count)
            test()
        }

    private fun fill(folder: Path, count: Int) {
        folder.createDirectory()
        repeat(count) { folder.resolve("file$it").createFile() }
    }

    private suspend fun WebDavTestScope.prepare() = client.prepareRequest("/") {
        method = HttpMethod("PROPFIND")
        headers["Depth"] = "infinity"
    }

    /** Nobody should have to wait for all of a large tree, nor should kdav keep it in memory. */
    @Test
    fun `a long answer is sent while it is written`() {
        val hasStart = CompletableDeferred<Unit>()
        test(count = 500, beforeSecond = { hasStart.await() }) {
            prepare().execute { response ->
                assertNull(response.headers["Content-Length"])
                val body = response.bodyAsChannel()
                val received = StringBuilder()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = withTimeout(10.seconds) { body.readAvailable(buffer) }
                    if (count < 0) break
                    received.append(buffer.decodeToString(0, count))
                    if ("file1" in received) hasStart.complete(Unit)
                }
                assertEquals(1003, received.split("<D:response>", "<response>").size - 1)
            }
        }
    }

    /**
     * What comes before that is right, but if the end came too, it would look as if there were no more files. This is a
     * real server, because only the connection shows that something is missing.
     */
    @Test
    fun `a long answer that cannot be finished is not complete`() = withTestDirectory { directory ->
        for (name in listOf("a", "b")) fill(directory.resolve(name), count = 500)
        val store = changed(testStore(directory)) { error("The disk is gone") }
        val server = embeddedServer(Netty, port = 0, host = "127.0.0.1") { routing { webDav(store) } }.start()
        try {
            val port = runBlocking { server.engine.resolvedConnectors().single().port }
            val request = HttpRequest.newBuilder(URI("http://127.0.0.1:$port/")).header("Depth", "infinity")
                .method("PROPFIND", HttpRequest.BodyPublishers.noBody()).build()
            HttpClient.newHttpClient().use { client ->
                assertFailsWith<IOException> { client.send(request, HttpResponse.BodyHandlers.ofString()) }
            }
            assertEquals(2, opened)
        } finally {
            server.stop(gracePeriodMillis = 0, timeoutMillis = 0)
        }
    }

    /** Then nothing has been sent yet, so the client can still be told. */
    @Test
    fun `a short answer that cannot be finished is an error`() = test(5, { error("The disk is gone") }) {
        assertEquals(500, prepare().execute { it.status.value })
    }
}
