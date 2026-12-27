package io.bouckaert.kdav.server.standards.rfc9112

import io.bouckaert.kdav.server.serverTest
import java.io.IOException
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** How a connection with HTTP/1.1 is used for several requests, and how it ends (RFC 9112 section 9). */
class ConnectionTest {
    /**
     * [Section 9.3.2](https://www.rfc-editor.org/rfc/rfc9112.html#section-9.3.2):
     *
     * > A server MAY process a sequence of pipelined requests in parallel if they all have safe methods
     *
     * These change something, so each has to see what the one before it has done. The client sends all of them without
     * waiting for an answer. There are not more because Netty closes a connection on which over 128 are waiting.
     */
    @Test
    fun `9_3_2 requests are done one after the other`() = serverTest {
        connect {
            repeat(20) {
                request("PUT /a", body = "$it")
                request("GET /a")
                request("MOVE /a", "Destination: /b")
                request("GET /b")
                request("DELETE /b")
                request("GET /b")
            }
            repeat(20) {
                assertEquals(201, response().status)
                assertEquals("$it", response().body)
                assertEquals(201, response().status)
                assertEquals("$it", response().body)
                assertEquals(204, response().status)
                assertEquals(404, response().status)
            }
        }
    }

    /**
     * [Section 9.3.2](https://www.rfc-editor.org/rfc/rfc9112.html#section-9.3.2):
     *
     * > it MUST send the corresponding responses in the same order that the requests were received.
     *
     * These have bodies that take the server many reads, so that some of a body is there before its request can start.
     */
    @Test
    fun `9_3_2 requests with large bodies wait for each other too`() = serverTest {
        val contents = List(5) { "$it".repeat(300_000 + it) }
        connect {
            for (content in contents) {
                request("PUT /a", body = content)
                request("GET /a")
            }
            contents.forEachIndexed { index, content ->
                assertEquals(if (index == 0) 201 else 204, response().status)
                assertTrue(content == response().body, "Request $index")
            }
        }
    }

    /**
     * [Section 9.6](https://www.rfc-editor.org/rfc/rfc9112.html#section-9.6):
     *
     * > A server that receives a "close" connection option MUST initiate closure of the connection (see below) after it
     * > sends the final response to the request that contained the "close" connection option. The server SHOULD send a
     * > "close" connection option in its final response on that connection. The server MUST NOT process any further
     * > requests received on that connection.
     *
     * The client sends a DELETE after that, together with the last request or once it has the answer.
     */
    @Test
    fun `9_6 nothing is done after the last request`() = serverTest {
        val file = directory.resolve("a")
        file.writeText("x")
        for (isAtOnce in listOf(true, false)) connect {
            request("GET /a", "Connection: close")
            if (isAtOnce) request("DELETE /a")
            val last = response()
            assertEquals("x" to "close", last.body to last["Connection"])
            if (!isAtOnce) request("DELETE /a")
            assertTrue(isAtEnd())
        }
        // This has to wait for a DELETE of the same file.
        connect {
            request("PUT /a", body = "y")
            assertEquals(204, response().status)
        }
        assertEquals("y", file.readText())
    }

    /**
     * [Section 9.6](https://www.rfc-editor.org/rfc/rfc9112.html#section-9.6):
     *
     * > If the server receives additional data from the client on a fully closed connection, such as another request
     * > sent by the client before receiving the server's response, the server's TCP stack will send a reset packet to
     * > the client; unfortunately, the reset packet might erase the client's unacknowledged input buffers before they
     * > can be read and interpreted by the client's HTTP parser.
     *
     * The client sends a whole file before it looks at the answer, which is that there is no such folder.
     */
    @Test
    fun `9_6 a client that is still sending gets the answer`() = serverTest {
        val content = "x".repeat(20_000_000)
        repeat(3) {
            connect {
                request("PUT /missing/a", "Connection: close", body = content)
                assertEquals(409, response().status)
                assertTrue(isAtEnd())
            }
        }
    }

    /**
     * [Section 9.6](https://www.rfc-editor.org/rfc/rfc9112.html#section-9.6):
     *
     * > The server then continues to read from the connection until it receives a corresponding close by the client, or
     * > until the server is reasonably certain that its own TCP stack has received the client's acknowledgement of the
     * > packet(s) containing the server's last response. Finally, the server fully closes the connection.
     *
     * This client has the answer, but goes on sending. kdav puts up with that for five seconds.
     */
    @Test
    fun `9_6 a client cannot keep the connection open`() = serverTest {
        connect {
            request("OPTIONS /", "Connection: close")
            assertEquals(200, response().status)
            assertTrue(isAtEnd())
            assertFailsWith<IOException> {
                repeat(100) {
                    send("x")
                    Thread.sleep(100)
                }
            }
        }
    }

    /**
     * [Section 9.3](https://www.rfc-editor.org/rfc/rfc9112.html#section-9.3):
     *
     * > A server MUST read the entire request message body or close the connection after sending its response;
     * > otherwise, the remaining data on a persistent connection would be misinterpreted as the next request.
     *
     * The body of a refused upload looks like a request to delete a file.
     */
    @Test
    fun `9_3 the body of a refused request is not another request`() = serverTest {
        directory.resolve("a").writeText("x")
        connect {
            request("PUT /missing/a", body = "DELETE /a HTTP/1.1\r\nHost: localhost\r\n\r\n")
            request("GET /a")
            assertEquals(409, response().status)
            assertEquals("x", response().body)
        }
        assertTrue(directory.resolve("a").exists())
    }
}
