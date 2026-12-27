package io.bouckaert.kdav.server.standards.rfc6585

import io.bouckaert.kdav.server.serverTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Additional status codes (RFC 6585). */
class StatusCodeTest {
    /**
     * [Section 5](https://www.rfc-editor.org/rfc/rfc6585.html#section-5):
     *
     * > The 431 status code indicates that the server is unwilling to process the request because its header fields are
     * > too large.
     *
     * and
     *
     * > It can be used both when the set of request header fields in total is too large, and when a single header field
     * > is at fault.
     */
    @Test
    fun `5 headers that are too large are refused as such`() = serverTest {
        val large = arrayOf("X: " + "a".repeat(100_000))
        val many = Array(1000) { "X-$it: " + "a".repeat(100) }
        for (headers in listOf(large, many)) connect {
            request("GET /", *headers)
            val response = response()
            assertEquals(431 to "close", response.status to response["Connection"])
            assertTrue(isAtEnd())
        }
    }
}
