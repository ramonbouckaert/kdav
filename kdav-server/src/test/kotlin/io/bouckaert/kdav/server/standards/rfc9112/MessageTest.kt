package io.bouckaert.kdav.server.standards.rfc9112

import io.bouckaert.kdav.server.serverTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What goes over a connection with HTTP/1.1 (RFC 9112). */
class MessageTest {
    /**
     * [Section 3](https://www.rfc-editor.org/rfc/rfc9112.html#section-3):
     *
     * > A server that receives a request-target longer than any URI it wishes to parse MUST respond with a 414 (URI Too
     * > Long) status code
     *
     * The connection is closed after that, because the server has not looked for the end of the request. The client
     * gets the answer nevertheless.
     */
    @Test
    fun `3 a URL that is too long is refused as such`() = serverTest {
        for (length in listOf(20_000, 2_000_000)) connect {
            request("GET /" + "a".repeat(length))
            val response = response()
            assertEquals(414 to "close", response.status to response["Connection"])
            assertTrue(isAtEnd())
        }
    }
}
