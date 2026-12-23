package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.davName
import io.bouckaert.kdav.webDavTest
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LivePropertyTest {
    @Test
    fun `15 entity properties agree with the GET headers`() = webDavTest {
        send("PUT", "/a.html", "hello") { headers["Content-Language"] = "en-AU" }
        val headers = send("GET", "/a.html").headers
        val result = propfind("/a.html")
        val pairs = mapOf(
            "getcontentlanguage" to "Content-Language", // 15.3
            "getcontentlength" to "Content-Length", // 15.4
            "getcontenttype" to "Content-Type", // 15.5
            "getetag" to "ETag", // 15.6
            "getlastmodified" to "Last-Modified", // 15.7
        )
        for ((property, header) in pairs) {
            assertNotNull(headers[header], header)
            assertEquals(headers[header], result.value("/a.html", property), property)
        }
    }

    @Test
    fun `15_1 creationdate is an RFC 3339 date-time`() = webDavTest {
        send("PUT", "/a", "x")
        val created = Instant.parse(propfind("/a").value("/a", "creationdate")!!)
        assertTrue(Duration.between(created, Instant.now()).abs().seconds < 60)
    }

    @Test
    fun `15_9 resourcetype is defined on every resource`() = webDavTest {
        send("PUT", "/a", "x")
        val result = propfind("/", "1")
        assertEquals("collection", result.properties("/")[davName("resourcetype")]!!.firstChild.localName)
        assertFalse(result.properties("/a")[davName("resourcetype")]!!.hasChildNodes())
    }
}
