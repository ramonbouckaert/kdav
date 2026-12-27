package io.bouckaert.kdav.fuse.standards.rfc9112

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.client.WebDavClient
import kotlin.test.Test
import kotlin.test.assertEquals

/** How long connections are used (RFC 9112 section 9). */
class ConnectionTest {
    /**
     * [Section 9.3](https://www.rfc-editor.org/rfc/rfc9112.html#section-9.3):
     *
     * > HTTP/1.1 defaults to the use of "persistent connections", allowing multiple requests and responses to be
     * > carried over a single connection. HTTP implementations SHOULD support persistent connections. ... Likewise, a
     * > client MUST read the entire response message body if it intends to reuse the same connection for a subsequent
     * > request.
     *
     * A new connection for each request would take several times as long. After a list, there is still something in the
     * answer that the client has no use for, and after an error too. It has to read that nevertheless.
     */
    @Test
    fun `9_3 one connection is enough`() = FakeServer.answering {
        val answer = "HTTP/1.1 404 Not Found\nContent-Length: 1000\n\n" + "x".repeat(1000)
        if (it.target == "/no") answer else FakeServer.xml(LIST + "<!-- ${"x".repeat(1000)} -->")
    }.use {
        val client = WebDavClient(it.url)
        repeat(5) { _ ->
            client.find("/a")
            client.list("/") { _, _ -> }
            runCatching { client.find("/no") }
            runCatching { client.delete("/no") }
        }
        assertEquals(20, it.requests.size)
        assertEquals(1, it.connectionCount)
    }

    /**
     * [Section 9.6](https://www.rfc-editor.org/rfc/rfc9112.html#section-9.6):
     *
     * > A client that receives a "close" connection option MUST cease sending requests on that connection and close the
     * > connection after reading the response message containing the "close" connection option
     *
     * The server only says this, but does not do it. If the client sent the next request on the old connection, the
     * server would still answer it here, but a real one would not.
     */
    @Test
    fun `9_6 a connection is not used again if the server does not want it`() = FakeServer.answering {
        FakeServer.xml(LIST).replace("\n\n", "\nConnection: close\n\n")
    }.use {
        val client = WebDavClient(it.url)
        repeat(3) { _ -> client.find("/a") }
        assertEquals(3, it.connectionCount)
    }

    private companion object {
        val LIST = "<multistatus xmlns=\"DAV:\">${FakeServer.resource("/a")}</multistatus>"
    }
}
