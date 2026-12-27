package io.bouckaert.kdav.protocol.method.write

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.client.clientTest
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/**
 * The format for a part of a file that [SabreDAV](https://sabre.io/dav/http-patch/) has made up. What RFC 5789 says
 * about PATCH itself is tested in `standards`.
 */
class PatchMethodTest {
    private val format = "application/x-sabredav-partialupdate"

    private suspend fun WebDavTestScope.patch(
        path: String,
        range: String?,
        body: String,
        vararg headers: Pair<String, String>,
        type: String? = format,
    ): HttpResponse = send("PATCH", path, body.toByteArray()) {
        if (type != null) this.headers["Content-Type"] = type
        if (range != null) this.headers["X-Update-Range"] = range
        for ((name, value) in headers) this.headers[name] = value
    }

    @Test
    fun `the examples of SabreDAV`() = webDavTest {
        val expected = mapOf(
            "bytes=0-3" to "----567890",
            "bytes=1-4" to "1----67890",
            "bytes=0-" to "----567890",
            "bytes=-4" to "123456----",
            "bytes=-2" to "12345678----",
            "bytes=2-" to "12----7890",
            "bytes=12-" to "1234567890\u0000\u0000----",
            "append" to "1234567890----",
        )
        for ((range, content) in expected) {
            send("PUT", "/a", "1234567890")
            assertEquals(HttpStatusCode.NoContent, patch("/a", range, "----").status, range)
            assertEquals(content, directory.resolve("a").readText(), range)
        }
    }

    @Test
    fun `other ways to write a range`() = webDavTest {
        val expected = mapOf(
            "BYTES=0-3" to "----567890",
            " Append " to "1234567890----",
            "bytes=10-13" to "1234567890----",
            "bytes=-0" to "1234567890----",
            "bytes=-11" to "----567890", // from the start, as in `Range`
            "bytes=-99999999999999999999" to "----567890",
        )
        for ((range, content) in expected) {
            send("PUT", "/a", "1234567890")
            assertEquals(HttpStatusCode.NoContent, patch("/a", range, "----").status, range)
            assertEquals(content, directory.resolve("a").readText(), range)
        }
    }

    @Test
    fun `a range that is invalid or does not fit the content changes nothing`() = webDavTest {
        send("PUT", "/a", "1234567890")
        val expected = mapOf(
            null to 400, "" to 400, "3" to 400, "bytes=" to 400, "bytes=-" to 400, "bytes=a-" to 400,
            "bytes=0-1,4-5" to 400, "appendix" to 400, "lines=0-3" to 400,
            "bytes=0-2" to 416, "bytes=0-4" to 416, "bytes=4-0" to 416, "bytes=0-99999999999999999999" to 416,
        )
        for ((range, status) in expected) assertEquals(status, patch("/a", range, "----").status.value, "$range")
        assertEquals(416, patch("/a", "bytes=5-4", "").status.value) // not even if there is nothing to write
        val twice = send("PATCH", "/a", "----".toByteArray()) {
            headers["Content-Type"] = format
            for (range in listOf("bytes=0-", "append")) headers.append("X-Update-Range", range)
        }
        assertEquals(400, twice.status.value)
        assertEquals("1234567890", text("/a"))
        assertEquals(listOf("a"), directory.listDirectoryEntries().map { it.name })
    }

    @Test
    fun `the media type has to be that of the format`() = clientTest("X-Update-Range: append") {
        directory.resolve("a").writeText("old")
        expect(415, "PATCH /a", "Content-Type: nonsense", body = "er")
        expect(415, "PATCH /a", "Content-Type: application/octet-stream", body = "er")
        expect(204, "PATCH /a", "Content-Type: Application/X-SabreDAV-PartialUpdate; charset=utf-8", body = "er")
        assertEquals("older", directory.resolve("a").readText())
    }

    @Test
    fun `a body without a length`() = clientTest("Content-Type: $format", "Transfer-Encoding: chunked") {
        directory.resolve("a").writeText("1234567890")
        expect(204, "PATCH /a", "X-Update-Range: bytes=1-8", body = "a longer")
        expect(204, "PATCH /a", "X-Update-Range: append", body = " text")
        expect(416, "PATCH /a", "X-Update-Range: bytes=1-9", body = "a longer")
        assertEquals("1a longer0 text", directory.resolve("a").readText())
    }

    @Test
    fun `nothing to write changes nothing`() = webDavTest {
        val etag = send("PUT", "/a", "1234567890").headers["ETag"]
        for (range in listOf("bytes=0-", "bytes=20-", "append")) {
            val response = patch("/a", range, "")
            assertEquals(HttpStatusCode.NoContent to etag, response.status to response.headers["ETag"], range)
        }
        assertEquals("1234567890", text("/a"))
    }

    @Test
    fun `a part that has nothing before it can be a new file`() = webDavTest {
        for ((name, range) in mapOf("a" to "bytes=0-", "b" to "append", "c" to "bytes=0-3", "d.txt" to "bytes=-2")) {
            assertEquals(HttpStatusCode.Created, patch("/$name", range, "----", "If-None-Match" to "*").status, range)
            assertEquals(412, patch("/$name", range, "++++", "If-None-Match" to "*").status.value, range)
            assertEquals("----", text("/$name"), range)
        }
        assertEquals("text/plain", send("GET", "/d.txt").headers["Content-Type"]?.substringBefore(';'))
        assertEquals(HttpStatusCode.NotFound, patch("/new", "bytes=1-", "----").status)
        assertEquals(HttpStatusCode.PreconditionFailed, patch("/new", "bytes=0-", "----", "If-Match" to "*").status)
        assertEquals(HttpStatusCode.Conflict, patch("/new/", "bytes=0-", "----").status)
        assertEquals(HttpStatusCode.Conflict, patch("/missing/new", "bytes=0-", "----").status)
        assertFalse(directory.resolve("new").exists())
    }

    @Test
    fun `PATCH works only on files`() = webDavTest {
        send("PUT", "/a", "x")
        redirect("/ref", "/a")
        for (path in listOf("/", "/ref")) for (type in listOf(format, null)) {
            val response = patch(path, "append", "x", "Apply-To-Redirect-Ref" to "T", type = type)
            assertEquals(HttpStatusCode.MethodNotAllowed, response.status, path)
            assertFalse("PATCH" in response.headers["Allow"]!!.split(", "), path)
            assertNull(response.headers["Accept-Patch"], path) // because that would mean that it works
        }
        assertEquals(HttpStatusCode.Found, patch("/ref", "append", "x").status)
    }

    @Test
    fun `a locked file needs the token`() = webDavTest {
        send("PUT", "/a", "old")
        val token = lockToken("/a")
        assertEquals(HttpStatusCode.Locked, patch("/a", "append", "er").status)
        assertEquals(HttpStatusCode.NoContent, patch("/a", "append", "er", "If" to "(<$token>)").status)
        assertEquals("older", text("/a"))
    }

    @Test
    fun `the answer has the new content if the client prefers that`() = webDavTest {
        send("PUT", "/a", "old")
        val response = patch("/a", "append", "er", "Prefer" to "return=representation")
        assertEquals("older", response.bodyAsText())
        assertEquals(send("GET", "/a").headers["ETag"], response.headers["ETag"])
    }

    @Test
    fun `every change gets a new entity tag`() = webDavTest {
        var etag = send("PUT", "/a", "0").headers["ETag"]!!
        for (i in 1..100) {
            val new = patch("/a", "bytes=0-0", "${i % 10}", "If-Match" to etag).headers["ETag"]!!
            assertNotEquals(etag, new)
            etag = new
        }
        assertEquals(HttpStatusCode.PreconditionFailed, patch("/a", "append", "x", "If-Match" to "\"other\"").status)
        assertEquals("0", text("/a"))
    }
}
