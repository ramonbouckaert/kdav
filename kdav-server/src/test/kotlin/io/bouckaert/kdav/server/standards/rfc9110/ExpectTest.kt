package io.bouckaert.kdav.server.standards.rfc9110

import io.bouckaert.kdav.Account
import io.bouckaert.kdav.Authentication
import io.bouckaert.kdav.PasswordHash
import io.bouckaert.kdav.User
import io.bouckaert.kdav.server.Http1Client
import io.bouckaert.kdav.server.serverTest
import io.netty.handler.codec.http2.Http2FrameTypes
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Clients that ask whether the server wants a body before they send it (RFC 9110 section 10.1.1). With large files,
 * that saves a lot if the answer is no.
 */
class ExpectTest {
    private val expect = "Expect: 100-continue"

    /** Sends the first part of a request that has a body of this [length]. */
    private fun Http1Client.announce(line: String, length: Int, vararg headers: String) =
        request(line, expect, "Content-Length: $length", *headers)

    /**
     * [Section 10.1.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-10.1.1):
     *
     * > an immediate 100 (Continue) response to encourage the client to send the request content.
     * >
     * > The origin server MUST NOT wait for the content before sending the 100 (Continue) response.
     *
     * The client sends nothing until it gets that. The connection can be used for more requests afterwards.
     */
    @Test
    fun `10_1_1 the server asks for a body that it wants`() = serverTest {
        connect {
            for (content in listOf("first", "second")) {
                announce("PUT /$content", content.length)
                assertEquals(100, response().status)
                send(content)
                assertEquals(201, response().status)
                assertEquals(content, directory.resolve(content).readText())
            }
            val body = "<propfind xmlns='DAV:'><propname/></propfind>"
            announce("PROPFIND /", body.length, "Content-Type: text/xml", "Depth: 0")
            assertEquals(100, response().status)
            send(body)
            assertEquals(207, response().status)
        }
    }

    /**
     * [Section 10.1.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-10.1.1):
     *
     * > an immediate response with a final status code, if that status can be determined by examining just the method,
     * > target URI, and header fields
     *
     * and
     *
     * > A server that responds with a final status code before reading the entire request content SHOULD indicate
     * > whether it intends to close the connection (e.g., see Section 9.6 of [HTTP/1.1]) or continue reading the
     * > request content.
     *
     * A client that has its answer usually does not send the body any more, but it can. kdav closes the connection, so
     * that nobody has to guess.
     */
    @Test
    fun `10_1_1 the server does not ask for a body if the request fails anyway`() = serverTest {
        val file = directory.resolve("a")
        file.writeText("old")
        val refused = mapOf(
            listOf("PUT /missing/a") to 409,
            listOf("PUT /a", "If-None-Match: *") to 412,
            listOf("PUT /a", "If: (<urn:uuid:0e8a0a4b-0000-4000-8000-000000000000>)") to 412,
            listOf("PUT /b", "Content-Encoding: gzip") to 415,
            listOf("DELETE /a") to 415,
        )
        for ((request, status) in refused) connect {
            announce(request.first(), 1_000_000_000, *request.drop(1).toTypedArray())
            val response = response()
            assertEquals(status to "close", response.status to response["Connection"], "$request")
            assertTrue(isAtEnd())
        }
        assertEquals("old", file.readText())
    }

    /**
     * [Section 10.1.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-10.1.1):
     *
     * > allows the origin server to immediately respond with an error message, such as 401 (Unauthorized) or 405
     * > (Method Not Allowed), before the client starts filling the pipes with an unnecessary data transfer.
     *
     * Many clients send their first request without a password, because they do not know yet that they need one.
     */
    @Test
    fun `10_1_1 the server does not ask for a body before it knows who sends it`() {
        val account = Account(User("alice"), PasswordHash.of("alice", "secret"))
        serverTest(Authentication(listOf(account), isSecure = false)) {
            connect {
                announce("PUT /a", 1_000_000_000)
                assertEquals(401, response().status)
            }
            assertFalse(directory.resolve("a").exists())
        }
    }

    /**
     * [Section 10.1.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-10.1.1):
     *
     * > A client that sends a 100-continue expectation is not required to wait for any specific length of time; such a
     * > client MAY proceed to send the content even if it has not yet received a response.
     *
     * and
     *
     * > A server MAY omit sending a 100 (Continue) response if it has already received some or all of the content for
     * > the corresponding request, or if the framing indicates that there is no content.
     */
    @Test
    fun `10_1_1 a client does not have to wait`() = serverTest {
        connect {
            request("PUT /a", expect, body = "content")
            assertEquals(201, response().status)
            request("PUT /b", expect, body = "")
            assertEquals(201, response().status)
            // This one gives up waiting just when it is refused.
            announce("PUT /missing/a", 10_000_000)
            assertEquals(409, response().status)
            send("x".repeat(10_000_000))
            assertTrue(isAtEnd())
        }
        assertEquals("content", directory.resolve("a").readText())
    }

    /**
     * [Section 10.1.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-10.1.1):
     *
     * > Upon receiving an HTTP/1.1 (or later) request that has a method, target URI, and complete header section that
     * > contains a 100-continue expectation and an indication that request content will follow, an origin server MUST
     * > send
     *
     * It is the same with HTTP/2, only that nothing has to be closed but the stream of the request.
     */
    @Test
    fun `10_1_1 the server asks for bodies over HTTP 2`() = serverTest {
        connectHttp2 {
            headers(1, "PUT", "/a", "expect" to "100-continue")
            assertEquals(100, read(1).status)
            data(1, "content".toByteArray(), isLast = true)
            assertEquals(201, response(1).status)
            assertEquals("content", directory.resolve("a").readText())

            headers(3, "PUT", "/missing/a", "expect" to "100-continue")
            assertEquals(409, response(3).status)
            assertEquals(Http2FrameTypes.RST_STREAM, read(3).type)

            headers(5, "PUT", "/b", "expect" to "100-continue", isLast = true)
            assertEquals(201, response(5).status)
        }
    }
}
