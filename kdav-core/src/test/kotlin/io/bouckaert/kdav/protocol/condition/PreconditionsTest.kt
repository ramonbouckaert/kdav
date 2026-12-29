package io.bouckaert.kdav.protocol.condition

import io.bouckaert.kdav.webDavTest
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.time.Instant
import kotlin.io.path.createDirectory
import kotlin.io.path.exists
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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

    /** The seconds of `If-Unmodified-Since` are the same for all of these, so it would not see a difference. */
    @Test
    fun `a condition can have an exact time`() = webDavTest {
        val folder = directory.resolve("d").createDirectory()
        val header = "X-KDAV-If-Unmodified-Since"
        val date = "If-Unmodified-Since" to "Tue, 29 Dec 2026 10:00:00 GMT"
        val time = Instant.parse("2026-12-29T10:00:00.123456789Z")
        Files.setLastModifiedTime(folder, FileTime.from(time))
        assertEquals("$time", propfind("/d/", body = modified).properties("/d/").values.single().textContent)
        assertEquals(412, status("DELETE", "/d/", header to "${time.minusNanos(1)}", date))
        // What makes no sense is ignored, like in HTTP, and then the date counts.
        val earlier = "If-Unmodified-Since" to "Tue, 29 Dec 2026 09:59:59 GMT"
        assertEquals(412, status("DELETE", "/d/", header to "nonsense", earlier))
        assertEquals(412, status("DELETE", "/d/", header to "$time", "If-Match" to "\"other\""))
        assertTrue(folder.exists())
        assertEquals(204, status("DELETE", "/d/", header to "$time", earlier))
        assertFalse(folder.exists())
        assertEquals(201, status("PUT", "/a", header to "$time", body = "x"))
    }

    private val modified =
        "<propfind xmlns='DAV:'><prop><modified xmlns='tag:bouckaert.io,2026:kdav'/></prop></propfind>"

    @Test
    fun `a request can have only one If header`() = webDavTest {
        send("PUT", "/a", "x")
        val response = send("PUT", "/a", "y") { repeat(2) { headers.append("If", "([\"other\"])") } }
        assertEquals(400, response.status.value)
        assertEquals("x", text("/a"))
    }
}
