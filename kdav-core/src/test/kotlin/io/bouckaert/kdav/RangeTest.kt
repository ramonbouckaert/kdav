package io.bouckaert.kdav

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Requests for part of a file, from RFC 9110 section 14. */
class RangeTest {
    private suspend fun WebDavTestScope.get(range: String, vararg headers: Pair<String, String>, path: String = "/a") =
        send("GET", path) { for ((name, value) in listOf("Range" to range, *headers)) this.headers[name] = value }

    private suspend fun assertPart(expected: String, range: String, response: HttpResponse) {
        assertEquals(206, response.status.value, range)
        assertEquals(expected, response.bodyAsText(), range)
        assertEquals("${expected.length}", response.headers["Content-Length"], range)
    }

    @Test
    fun `one range of bytes`() = webDavTest {
        send("PUT", "/a", "0123456789")
        for ((range, part, place) in listOf(
            Triple("bytes=2-4", "234", "2-4"), Triple("bytes=0-0", "0", "0-0"), Triple("bytes=9-9", "9", "9-9"),
            Triple("bytes=7-", "789", "7-9"), Triple("bytes=0-", "0123456789", "0-9"),
            Triple("bytes=8-100", "89", "8-9"), Triple("bytes=-3", "789", "7-9"),
            Triple("bytes=-100", "0123456789", "0-9"), Triple("BYTES=2-4", "234", "2-4"),
            Triple("bytes=5-99999999999999999999999", "56789", "5-9"),
            Triple("bytes=-99999999999999999999999", "0123456789", "0-9"),
        )) {
            val response = get(range)
            assertPart(part, range, response)
            assertEquals("bytes $place/10", response.headers["Content-Range"], range)
        }
    }

    @Test
    fun `a range that is not in the file`() = webDavTest {
        send("PUT", "/a", "0123456789")
        for (range in listOf("bytes=10-", "bytes=10-20", "bytes=-0", "bytes=99999999999999999999999-")) {
            val response = get(range)
            assertEquals(416, response.status.value, range)
            assertEquals("bytes */10", response.headers["Content-Range"], range)
        }
    }

    @Test
    fun `the whole file is sent if the range is invalid, or there are several`() = webDavTest {
        send("PUT", "/a", "0123456789")
        send("PUT", "/empty", "")
        for (range in listOf(
            "bytes=4-2", "bytes=-", "bytes=", "bytes", "", "bytes=a-b", "bytes=1", "bytes=--1", "lines=1-2",
            "bytes=0-1,3-4", "bytes=\u0661-\u0662",
        )) {
            val response = get(range)
            assertEquals(200, response.status.value, range)
            assertEquals("0123456789", response.bodyAsText(), range)
            assertNull(response.headers["Content-Range"], range)
        }
        for (range in listOf("bytes=0-", "bytes=-1")) assertEquals(200, get(range, path = "/empty").status.value)
    }

    @Test
    fun `only GET has ranges`() = webDavTest {
        send("PUT", "/a", "0123456789")
        for (method in listOf("GET", "HEAD")) {
            assertEquals("bytes", send(method, "/a").headers["Accept-Ranges"], method)
        }
        val head = send("HEAD", "/a") { headers["Range"] = "bytes=2-4" }
        assertEquals(200, head.status.value)
        assertEquals("10", head.headers["Content-Length"])
        val put = send("PUT", "/a", "abcdef") {
            headers["Range"] = "bytes=2-4"
            headers["Prefer"] = "return=representation"
        }
        assertEquals("abcdef", put.bodyAsText())
    }

    @Test
    fun `the headers are those of the whole file`() = webDavTest {
        send("PUT", "/a", "0123456789") { headers["Content-Language"] = "en" }
        val whole = send("GET", "/a")
        val part = get("bytes=2-4")
        for (name in listOf("ETag", "Last-Modified", "Content-Type", "Content-Language", "Accept-Ranges")) {
            assertEquals(whole.headers[name], part.headers[name], name)
        }
    }

    @Test
    fun `other conditions come first`() = webDavTest {
        send("PUT", "/a", "0123456789")
        val etag = send("HEAD", "/a").headers["ETag"]!!
        assertEquals(304, get("bytes=2-4", "If-None-Match" to etag).status.value)
        assertEquals(412, get("bytes=2-4", "If-Match" to "\"other\"").status.value)
        assertEquals(206, get("bytes=2-4", "If-Match" to etag).status.value)
        assertEquals(304, get("bytes=99-", "If-None-Match" to etag).status.value)
    }

    @Test
    fun `If-Range sends the whole file if it has changed`() = webDavTest {
        send("PUT", "/a", "0123456789")
        val head = send("HEAD", "/a")
        val etag = head.headers["ETag"]!!
        val part = get("bytes=2-4", "If-Range" to etag)
        assertPart("234", etag, part)
        assertEquals(etag, part.headers["ETag"])
        // The client has the others already (section 15.3.7).
        for (name in listOf("Last-Modified", "Content-Type")) assertNull(part.headers[name], name)

        // The date is not enough: the file could have changed twice in one second (section 8.8.2.2).
        for (validator in listOf("\"other\"", "W/$etag", head.headers["Last-Modified"]!!, "nonsense", "")) {
            for (range in listOf("bytes=2-4", "bytes=99-")) {
                val response = get(range, "If-Range" to validator)
                assertEquals(200, response.status.value, validator)
                assertEquals("0123456789", response.bodyAsText(), validator)
            }
        }
    }

    @Test
    fun `part of a version`() = webDavTest {
        val version = versionedFile("/a", "0123456789")
        send("PUT", "/a", "abcdefghij")
        assertPart("234", version, get("bytes=2-4", path = version))
    }

    @Test
    fun `parts of a large file`() = webDavTest {
        val content = (0 until 300_000).joinToString("") { "%07d ".format(it) }
        send("PUT", "/a", content)
        for (range in listOf(0..99_999, 1_234_567..1_999_999, 2_399_990..2_399_999)) {
            assertPart(content.substring(range), "$range", get("bytes=${range.first}-${range.last}"))
        }
    }
}
