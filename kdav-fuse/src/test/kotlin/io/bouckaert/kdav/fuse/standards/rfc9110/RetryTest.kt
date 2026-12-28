package io.bouckaert.kdav.fuse.standards.rfc9110

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.client.Place
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.readText
import java.io.IOException
import java.nio.ByteBuffer
import java.time.Instant
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Requests that are sent again after the connection was lost (RFC 9110 section 9.2.2). */
class RetryTest {
    /** A server that closes the connection instead of an answer, but only for the first [count] requests. */
    private fun failing(count: Int): FakeServer {
        var number = 0
        return FakeServer { request, output ->
            (number++ >= count).also { hasAnswer ->
                val answer = if (request.method == "PROPFIND") FakeServer.found("/a") else FakeServer.empty(204)
                if (hasAnswer) output.write(FakeServer.text(answer))
            }
        }
    }

    /**
     * [Section 9.2.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-9.2.2):
     *
     * > For example, if a client sends a PUT request and the underlying connection is closed before any response is
     * > received, then the client can establish a new connection and retry the idempotent request.
     *
     * A server that is restarted closes connections that the client still wants to use. No program should notice. These
     * requests have the same result if they are done twice.
     */
    @Test
    fun `9_2_2 what can be done twice is sent again`() {
        val requests = listOf<(WebDavClient) -> Unit>(
            { it.find("/a") }, { it.list("/") { _, _ -> } }, { it.clear("/a") }, { it.setExecutable("/a", true) },
            { it.setModified("/a", Instant.EPOCH) }, { it.write("/a", Place.At(5), ByteBuffer.allocate(1), null) },
        )
        for (request in requests) {
            failing(1).use {
                request(WebDavClient(it.url))
                assertEquals(2, it.requests.size)
                assertEquals(it.requests[0].head, it.requests[1].head)
                assertEquals(it.requests[0].body, it.requests[1].body)
            }
        }
    }

    /**
     * [Section 9.2.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-9.2.2):
     *
     * > A client SHOULD NOT automatically retry a request with a non-idempotent method unless it has some means to know
     * > that the request semantics are actually idempotent, regardless of the method, or some means to detect that the
     * > original request was never applied.
     *
     * To add something at the end twice would change the file. The others are idempotent for the RFC, because in the
     * end the server is in the same state. But if the first request has worked, the second one fails, and the program
     * would hear that the file it has just created already exists. So these are not sent again either.
     */
    @Test
    fun `9_2_2 what cannot be done twice is not sent again`() {
        val requests = listOf<(WebDavClient) -> Unit>(
            { it.write("/a", Place.End, ByteBuffer.allocate(1), null) }, { it.create("/a") }, { it.createFolder("/a") },
            { it.createLink("/a", "b") }, { it.move("/a", "/b", isFolder = false) }, { it.delete("/a") },
            { it.deleteFolder("/a", modified = Instant.EPOCH) },
        )
        for (request in requests) {
            failing(1).use {
                assertFailsWith<IOException> { request(WebDavClient(it.url)) }
                assertEquals(1, it.requests.size, "${it.requests}")
            }
        }
    }

    /**
     * [Section 9.2.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-9.2.2):
     *
     * > A client SHOULD NOT automatically retry a failed automatic retry.
     *
     * So there may be two requests at most, and then the program has to hear that it did not work.
     */
    @Ignore(
        "kdav-fuse tries up to three times more, and waits for 100, 200 and 400 milliseconds before that. Most " +
            "programs do not expect that a disk fails, and many give up or lose data if it does. A second attempt " +
            "right after the first helps if the server has closed an old connection, but not if a laptop changes " +
            "from one network to another, or while the server restarts. The rule is there so that clients do not " +
            "make it worse for a server with too much to do. Three requests in 0.7 seconds, and only if the " +
            "connection was lost, are no danger for one. After an answer, whatever it is, nothing is sent again.",
    )
    @Test
    fun `9_2_2 what has failed twice is not sent again`() = failing(10).use {
        assertFailsWith<IOException> { WebDavClient(it.url).find("/a") }
        assertEquals(2, it.requests.size)
    }

    /**
     * [Section 9.2.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-9.2.2):
     *
     * > Idempotent methods are distinguished because the request can be repeated automatically if a communication
     * > failure occurs before the client is able to read the server's response.
     *
     * An answer is not a failure of the communication, also if it is an error of the server that could go away. To
     * repeat the request would only add to its work.
     */
    @Test
    fun `9_2_2 nothing is sent again after an answer`() {
        for (status in listOf(429, 500, 502, 503)) {
            FakeServer.always(FakeServer.empty(status, "Retry-After: 0")).use {
                assertFailsWith<IOException> { WebDavClient(it.url).find("/a") }
                assertFailsWith<IOException> { WebDavClient(it.url).readText("/a") }
                assertEquals(2, it.requests.size)
            }
        }
    }
}
