package io.bouckaert.kdav.protocol.http

import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsText
import kotlin.test.Test
import kotlin.test.assertEquals

/** Requests for part of a file. RFC conformance is tested in `standards`. */
class RangeTest {
    @Test
    fun `parts of a large file`() = webDavTest {
        val content = (0 until 300_000).joinToString("") { "%07d ".format(it) }
        send("PUT", "/a", content)
        for (range in listOf(0..99_999, 1_234_567..1_999_999, 2_399_990..2_399_999)) {
            val part = send("GET", "/a") { headers["Range"] = "bytes=${range.first}-${range.last}" }
            assertEquals(206, part.status.value, "$range")
            assertEquals(content.substring(range), part.bodyAsText(), "$range")
        }
    }

    @Test
    fun `several ranges get the whole file`() = webDavTest {
        send("PUT", "/a", "0123456789")
        val response = send("GET", "/a") { headers["Range"] = "bytes=0-1,3-4" }
        assertEquals(200, response.status.value)
        assertEquals("0123456789", response.bodyAsText())
    }
}
