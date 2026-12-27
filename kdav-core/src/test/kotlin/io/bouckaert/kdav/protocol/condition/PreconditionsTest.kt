package io.bouckaert.kdav.protocol.condition

import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** What RFC 9110 does not say about conditions. The rest is tested in `standards`. */
class PreconditionsTest {
    @Test
    fun `the files of the browser page have an ETag but no time`() = webDavTest {
        val asset = Regex("""/\.kdav-listing/assets/[\w-]+\.js""").find(text("/"))!!.value
        val etag = send("GET", asset).headers["ETag"]!!
        assertEquals(304, status("GET", asset, "If-None-Match" to etag))
        assertEquals(412, status("GET", asset, "If-Match" to "\"other\""))
        assertEquals(200, status("GET", asset, "If-Unmodified-Since" to "Sun, 06 Nov 1994 08:49:37 GMT"))
        assertEquals(200, status("GET", asset, "If-Modified-Since" to "Fri, 31 Dec 9999 23:59:59 GMT"))
    }

    @Test
    fun `a request can have only one If header`() = webDavTest {
        send("PUT", "/a", "x")
        val response = send("PUT", "/a", "y") { repeat(2) { headers.append("If", "([\"other\"])") } }
        assertEquals(400, response.status.value)
        assertEquals("x", text("/a"))
    }
}
