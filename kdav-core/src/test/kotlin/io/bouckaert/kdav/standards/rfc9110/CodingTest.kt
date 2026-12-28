package io.bouckaert.kdav.standards.rfc9110

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.decoded
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Answers that are compressed (RFC 9110 [section 8.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.4) and
 * [section 12.5.3](https://www.rfc-editor.org/rfc/rfc9110.html#section-12.5.3)). What requests have is in
 * [ContentTest].
 */
class CodingTest {
    private suspend fun WebDavTestScope.file(type: String = "text/plain", content: String = TEXT) =
        send("PUT", "/a", content) { headers["Content-Type"] = type }

    private suspend fun WebDavTestScope.ask(method: String, path: String, vararg headers: Pair<String, String>) =
        send(method, path) { headers.forEach { (name, value) -> this.headers[name] = value } }

    private val HttpResponse.coding get() = headers["Content-Encoding"]

    private suspend fun HttpResponse.text() = bodyAsBytes().decoded(coding).decodeToString()

    /**
     * [Section 12.5.3](https://www.rfc-editor.org/rfc/rfc9110.html#section-12.5.3):
     *
     * > If the representation has no content coding, then it is acceptable by default unless specifically excluded by
     * > the Accept-Encoding header field stating either "identity;q=0" or "*;q=0" without a more specific entry for
     * > "identity".
     *
     * > If the representation's content coding is one of the content codings listed in the Accept-Encoding field value,
     * > then it is acceptable unless it is accompanied by a qvalue of 0.
     *
     * > When selecting between multiple content codings that have the same purpose, the acceptable content coding with
     * > the highest non-zero qvalue is preferred.
     *
     * > An Accept-Encoding header field with a field value that is empty implies that the user agent does not want any
     * > content coding in response.
     *
     * Among those that the client likes the same, zstd is the best and none is the worst. If kdav has nothing that the
     * client accepts, it sends the file as it is, because it could only send an error otherwise.
     */
    @Test
    fun `12_5_3 the client decides how an answer is compressed`() = webDavTest {
        file()
        val expected = mapOf(
            "zstd" to "zstd", "gzip" to "gzip", "gzip, zstd" to "zstd", "gzip, deflate, br, zstd" to "zstd",
            "GZIP" to "gzip", "x-gzip" to "gzip", "gzip, deflate" to "gzip", "*" to "zstd", "zstd;q=0, *" to "gzip",
            "zstd;q=0.5, gzip" to "gzip", "zstd;q=0.5,gzip;q=0.4" to "zstd", "zstd ; q=0 , gzip ; Q=0.001" to "gzip",
            "gzip, identity" to "gzip", "gzip;q=0.5, identity" to null, "identity;q=0.5, gzip" to "gzip",
            "" to null, "identity" to null, "br, deflate" to null, "zstd;q=0, gzip;q=0" to null, "*;q=0" to null,
            "gzip;q=x" to null, ",;q=1,gzip,," to "gzip", "br, identity;q=0" to null,
        )
        for ((header, coding) in expected) {
            val response = ask("GET", "/a", "Accept-Encoding" to header)
            assertEquals(200 to coding, response.status.value to response.coding, header)
            assertEquals(TEXT, response.text(), header)
            assertEquals("Accept-Encoding", response.headers["Vary"], header)
        }
        val response = send("GET", "/a") { listOf("br", "gzip").forEach { headers.append("Accept-Encoding", it) } }
        assertEquals("gzip", response.coding)
        assertNull(send("GET", "/a").coding)
    }

    /**
     * [Section 8.8.3.3](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.8.3.3):
     *
     * > Content codings are a property of the representation data, so a strong entity tag for a content-encoded
     * > representation has to be distinct from the entity tag of an unencoded representation to prevent potential
     * > conflicts during cache updates and range requests.
     *
     * [Section 9.3.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-9.3.2):
     *
     * > The server SHOULD send the same header fields in response to a HEAD request as it would have sent if the
     * > request method had been GET. However, a server MAY omit header fields for which a value is determined only
     * > while generating the content.
     *
     * The tag without compression is the one that PROPFIND reports. How long the file is when it is compressed turns
     * out only when kdav does that, so HEAD does not say it.
     */
    @Test
    fun `8_8_3_3 and 9_3_2 the file has another ETag if it is compressed`() = webDavTest {
        file()
        val tags = listOf(null, "gzip", "zstd").map { coding ->
            val headers = if (coding == null) emptyArray() else arrayOf("Accept-Encoding" to coding)
            val get = ask("GET", "/a", *headers)
            val head = ask("HEAD", "/a", *headers)
            val fields = listOf("ETag", "Content-Encoding", "Content-Type", "Vary", "Last-Modified")
            for (name in fields) assertEquals(get.headers[name], head.headers[name], "$coding $name")
            assertEquals(coding, head.coding)
            assertEquals("${get.bodyAsBytes().size}", get.headers["Content-Length"], coding)
            assertEquals("${TEXT.length}".takeIf { coding == null }, head.headers["Content-Length"])
            get.headers["ETag"]!!
        }
        assertEquals(tags, tags.distinct())
        val listed = propfind("/a", body = "<propfind xmlns='DAV:'><prop><getetag/></prop></propfind>")
        assertEquals(tags.first(), listed.value("/a", "getetag"))
    }

    /**
     * [Section 13.1.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.2):
     *
     * > If-None-Match is primarily used in conditional GET requests to enable efficient updates of cached information
     * > with a minimum amount of transaction overhead.
     *
     * [Section 15.4.5](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.4.5):
     *
     * > The server generating a 304 response MUST generate any of the following header fields that would have been sent
     * > in a 200 (OK) response to the same request: * Content-Location, Date, ETag, and Vary
     *
     * A client can have the file from a time when it did not ask for compression, or have its tag from PROPFIND. What
     * it has is still right, so it must not get all of the file again. But if it cannot undo the compression, a tag of
     * something compressed is not its own.
     */
    @Test
    fun `13_1_2 and 15_4_5 whoever has the file in any way that it accepts does not get it again`() = webDavTest {
        file()
        val all = "Accept-Encoding" to "gzip, zstd"
        val plain = send("GET", "/a").headers["ETag"]!!
        val gzip = ask("GET", "/a", "Accept-Encoding" to "gzip").headers["ETag"]!!
        val zstd = ask("GET", "/a", all).headers["ETag"]!!
        for (method in listOf("GET", "HEAD")) for (tag in listOf(plain, gzip, zstd)) {
            for (header in listOf(tag, "W/$tag", "\"other\", $tag")) {
                val response = ask(method, "/a", all, "If-None-Match" to header)
                assertEquals(304, response.status.value, header)
                assertEquals(tag to "Accept-Encoding", response.headers["ETag"] to response.headers["Vary"])
            }
            val response = ask(method, "/a", all, "If-Match" to tag)
            assertEquals(200 to tag, response.status.value to response.headers["ETag"])
        }
        assertEquals(304, ask("GET", "/a", all, "If-None-Match" to "*").status.value)
        assertEquals(200, ask("GET", "/a", "Accept-Encoding" to "gzip", "If-None-Match" to zstd).status.value)
        assertEquals(200, ask("GET", "/a", "If-None-Match" to gzip).status.value)
        assertEquals(412, ask("GET", "/a", "If-Match" to gzip).status.value)
        send("PUT", "/a", TEXT + "more")
        for (tag in listOf(plain, gzip, zstd)) {
            assertEquals(200, ask("GET", "/a", all, "If-None-Match" to tag).status.value)
            assertEquals(412, ask("GET", "/a", all, "If-Match" to tag).status.value)
        }
    }

    /**
     * [Section 13.1.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.1):
     *
     * > If-Match is most often used with state-changing methods (e.g., POST, PUT, DELETE) to prevent accidental
     * > overwrites when multiple user agents might be acting in parallel on the same resource (i.e., to prevent the
     * > "lost update" problem).
     *
     * An editor that got the file compressed knows only the tag of that. It has seen the current content nevertheless,
     * so it may replace it. The same goes for the header `If` of WebDAV (RFC 4918 section 10.4).
     */
    @Test
    fun `13_1_1 whoever has got the file compressed can change it`() = webDavTest {
        for (coding in listOf("gzip", "zstd")) {
            file()
            val old = ask("GET", "/a", "Accept-Encoding" to coding).headers["ETag"]!!
            assertEquals(412, status("PUT", "/a", "If-None-Match" to old, body = "x"))
            assertEquals(412, status("PUT", "/a", "If" to "(Not [$old])", body = "x"))
            assertEquals(204, status("PUT", "/a", "If-Match" to old, body = TEXT + coding))
            assertEquals(412, status("PUT", "/a", "If-Match" to old, body = "x"))
            assertEquals(412, status("PUT", "/a", "If" to "([$old])", body = "x"))
            val new = ask("GET", "/a", "Accept-Encoding" to coding).headers["ETag"]!!
            assertEquals(204, status("PUT", "/a", "If" to "([$new])", body = "x"))
        }
    }

    /**
     * [Section 14.1.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-14.1.2):
     *
     * > If the representation data has a content coding applied, each byte range is calculated with respect to the
     * > encoded sequence of bytes, not the sequence of underlying bytes that would be obtained after decoding.
     *
     * kdav would have to compress all that comes before to know what is there. So whoever wants a part gets it from the
     * file as it is, with the tag of that. If somebody has the start of a compressed file and wants the rest of the
     * same, they get all of it, because `If-Range` says so.
     */
    @Test
    fun `14_1_2 a part is never one of the compressed file`() = webDavTest {
        file()
        val plain = send("GET", "/a").headers["ETag"]!!
        val all = "Accept-Encoding" to "gzip, zstd"
        val range = "Range" to "bytes=100-199"
        for (headers in listOf(arrayOf(all, range), arrayOf(all, range, "If-Range" to plain))) {
            val part = ask("GET", "/a", *headers)
            assertEquals(206 to null, part.status.value to part.coding)
            assertEquals(TEXT.substring(100, 200), part.text())
            assertEquals("bytes 100-199/${TEXT.length}" to plain, part.headers["Content-Range"] to part.headers["ETag"])
        }
        val compressed = ask("GET", "/a", all).headers["ETag"]!!
        val again = ask("GET", "/a", all, range, "If-Range" to compressed)
        assertEquals(200 to compressed, again.status.value to again.headers["ETag"])
        assertEquals(TEXT, again.text())
        assertEquals(412, ask("GET", "/a", all, range, "If-Match" to compressed).status.value)
    }

    /**
     * [Section 14.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-14.1):
     *
     * > Representation data can be partitioned into subranges when there are addressable structural units inherent to
     * > that data's content coding or media type. ... Range units are intended to be extensible
     *
     * [Section 14.1.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-14.1.1):
     *
     * > The range unit name determines what kinds of range-spec are applicable to its own specifiers.
     *
     * With the units of kdav, the numbers are those of the file, but the part is sent compressed. `kdav-fuse` uses
     * them. As the file itself is not compressed, there is no `Content-Encoding`, and the tag is that of the file. If
     * a part would not become smaller, it is sent as it is, and `Content-Range` says so with the usual unit. In both,
     * the numbers are the same.
     */
    @Test
    fun `14_1 kdav has units for parts that are sent compressed`() = webDavTest {
        file()
        val etag = send("GET", "/a").headers["ETag"]!!
        val size = TEXT.length
        for (coding in listOf("gzip", "zstd")) {
            val expected = mapOf(
                "0-${size - 1}" to 0..<size, "0-" to 0..<size, "100-1123" to 100..1123,
                "-2000" to size - 2000..<size, "${size - 5000}-${size + 100}" to size - 5000..<size,
            )
            for (range in listOf("7-7", "0-1022", "-5")) {
                val small = ask("GET", "/a", "Range" to "kdav-$coding=$range")
                val usual = ask("GET", "/a", "Range" to "bytes=$range")
                assertEquals(206 to usual.text(), small.status.value to small.text())
                assertEquals(usual.headers["Content-Range"], small.headers["Content-Range"])
            }
            for ((range, part) in expected) for (condition in listOf("If-Match", "If-Range")) {
                val response = ask("GET", "/a", "Range" to "kdav-$coding=$range", condition to etag)
                assertEquals(206, response.status.value, range)
                assertEquals("kdav-$coding ${part.first}-${part.last}/$size", response.headers["Content-Range"], range)
                assertNull(response.coding)
                assertEquals("${response.bodyAsBytes().size}", response.headers["Content-Length"], "It is what is sent")
                assertEquals(etag, response.headers["ETag"])
                assertEquals(TEXT.substring(part), response.bodyAsBytes().decoded(coding).decodeToString(), range)
            }
            val after = ask("GET", "/a", "Range" to "KDAV-$coding=$size-")
            assertEquals(416 to "kdav-$coding */$size", after.status.value to after.headers["Content-Range"])
            send("PUT", "/b", TEXT) { headers["Content-Type"] = "image/jpeg" }
            val image = ask("GET", "/b", "Range" to "kdav-$coding=0-4999")
            assertEquals(206 to "bytes 0-4999/$size", image.status.value to image.headers["Content-Range"])
            assertEquals(TEXT.take(5000), image.text())
            send("PUT", "/c", TEXT) { headers["Content-Type"] = "application/octet-stream" }
            val unknown = ask("GET", "/c", "Range" to "kdav-$coding=0-4999")
            assertEquals("kdav-$coding 0-4999/$size", unknown.headers["Content-Range"])
            for (wrong in listOf("4-2", "", "a-b", "1-2,4-5")) {
                val whole = ask("GET", "/a", "Range" to "kdav-$coding=$wrong")
                assertEquals(200 to TEXT, whole.status.value to whole.text(), wrong)
            }
        }
    }

    /**
     * [Section 14.3](https://www.rfc-editor.org/rfc/rfc9110.html#section-14.3):
     *
     * > The "Accept-Ranges" field in a response indicates whether an upstream server supports range requests for the
     * > target resource.
     *
     * [Section 12.5.3](https://www.rfc-editor.org/rfc/rfc9110.html#section-12.5.3):
     *
     * > When sent by a server in a response, Accept-Encoding provides information about which content codings are
     * > preferred in the content of a subsequent request to the same resource.
     *
     * [Section 9.3.7](https://www.rfc-editor.org/rfc/rfc9110.html#section-9.3.7):
     *
     * > A server generating a successful response to OPTIONS SHOULD send any header that might indicate optional
     * > features implemented by the server and applicable to the target resource (e.g., Allow), including potential
     * > extensions not defined by this specification.
     *
     * Clients ask the collection that they start with, so it says what goes for the files in it. The answer to GET has
     * only the usual unit, because some clients look for exactly that.
     */
    @Test
    fun `9_3_7 and 12_5_3 and 14_3 OPTIONS says what can be compressed`() = webDavTest {
        file()
        for (path in listOf("/a", "/")) {
            val headers = send("OPTIONS", path).headers
            assertEquals("bytes, kdav-zstd, kdav-gzip", headers["Accept-Ranges"], path)
            assertEquals("zstd, gzip", headers["Accept-Encoding"], path)
        }
        val unmapped = send("OPTIONS", "/new").headers
        assertEquals(null to "zstd, gzip", unmapped["Accept-Ranges"] to unmapped["Accept-Encoding"])
        assertEquals("bytes", send("GET", "/a").headers["Accept-Ranges"])
    }

    /**
     * [Section 12.5.5](https://www.rfc-editor.org/rfc/rfc9110.html#section-12.5.5):
     *
     * > An origin server SHOULD generate a Vary header field on a cacheable response when it wishes that response to be
     * > selectively reused for subsequent requests.
     *
     * Images and archives would not become smaller, and what is tiny is sent in one packet anyway. These are the same
     * for everybody, so a cache needs only one of them.
     */
    @Test
    fun `12_5_5 only what can become smaller is compressed, and depends on the client`() = webDavTest {
        val compressed = listOf(
            "text/csv; charset=utf-8", "TEXT/HTML", "application/json", "image/svg+xml", "application/ld+json",
        )
        for (type in compressed) {
            file(type)
            val response = ask("GET", "/a", "Accept-Encoding" to "zstd")
            assertEquals("zstd" to "Accept-Encoding", response.coding to response.headers["Vary"], type)
        }
        val others = listOf("image/jpeg", "application/zip", "application/octet-stream").map { it to TEXT } +
            ("text/plain" to "x".repeat(1023)) + ("text/plain" to "")
        for ((type, content) in others) {
            file(type, content)
            val response = ask("GET", "/a", "Accept-Encoding" to "zstd")
            assertEquals(null to null, response.coding to response.headers["Vary"], type)
            assertEquals("${content.length}", response.headers["Content-Length"])
            assertEquals(content, response.text())
        }
    }

    /**
     * [Section 8.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.4):
     *
     * > Content-Encoding is primarily used to allow a representation's data to be compressed without losing the
     * > identity of its underlying media type.
     *
     * A list of thousands of files is mostly the same words again and again, whether it is WebDAV's, the page for
     * browsers, or only its rows. The page needs a style and a script, which have ETags too.
     */
    @Test
    fun `8_4 lists of files are compressed, and what the page needs`() = webDavTest {
        repeat(200) { send("PUT", "/file $it", "") }
        val script = assertNotNull(Regex("""/\.kdav-listing/assets/[\w-]+\.js""").find(text("/"))).value
        for (coding in listOf("gzip", "zstd")) {
            val accepted = "Accept-Encoding" to coding
            val lists = listOf("PROPFIND" to "/", "GET" to "/", "GET" to "/?action=rows", "GET" to "/?action=sorted")
            for ((method, path) in lists) {
                val response = ask(method, path, accepted, "Depth" to "1")
                assertEquals(coding, response.coding, path)
                assertContains(response.headers.getAll("Vary").orEmpty(), "Accept-Encoding", path)
                val sent = response.bodyAsBytes()
                val content = sent.decoded(coding).decodeToString()
                repeat(200) { assertContains(content, "file%20$it") }
                assertTrue(sent.size < content.length / 3, "$method $path")
            }
            val plain = send("GET", script)
            val response = ask("GET", script, accepted)
            assertEquals(coding, response.coding)
            assertEquals(plain.text(), response.text())
            for (tag in listOf(plain, response).map { it.headers["ETag"]!! }) {
                assertEquals(304, ask("GET", script, accepted, "If-None-Match" to tag).status.value)
            }
            val head = ask("HEAD", script, accepted)
            assertEquals(coding to null, head.coding to head.headers["Content-Length"])
            assertEquals(coding, ask("HEAD", "/", accepted).coding)
            assertNull(ask("GET", "/?action=davmount", accepted).coding)
        }
        assertEquals(1, listOf(null, "gzip", "zstd").map { coding ->
            ask("PROPFIND", "/", "Accept-Encoding" to coding.orEmpty()).text()
        }.toSet().size)
    }

    private companion object {
        val TEXT = (0..2_000).joinToString("\n") { "line $it" }
    }
}
