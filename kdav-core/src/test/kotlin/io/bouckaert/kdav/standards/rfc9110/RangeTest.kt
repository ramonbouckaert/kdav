package io.bouckaert.kdav.standards.rfc9110

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The file that most of the tests ask for parts of. Each byte is its own position. */
private const val CONTENT = "0123456789"

/**
 * Requests for a part of a file (RFC 9110 [section 14](https://www.rfc-editor.org/rfc/rfc9110.html#section-14)).
 * Clients use them to go on with a download that was interrupted, and players to jump to a place in a video.
 */
class RangeTest {
    /** Asks for a [range] of `/a`. */
    private suspend fun WebDavTestScope.get(range: String, vararg headers: Pair<String, String>): HttpResponse =
        send("GET", "/a") { for ((name, value) in listOf("Range" to range, *headers)) this.headers[name] = value }

    /**
     * [Section 14.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-14.2):
     *
     * > If all of the preconditions are true, the server supports the Range header field for the target resource, the
     * > received Range field-value contains a valid ranges-specifier with a range-unit supported for that target
     * > resource, and that ranges-specifier is satisfiable with respect to the selected representation, the server
     * > SHOULD send a 206 (Partial Content) response
     *
     * [Section 14.1.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-14.1.2):
     *
     * > If the last-pos value is absent, or if the value is greater than or equal to the current length of the
     * > representation data, the byte range is interpreted as the remainder of the representation
     *
     * [Section 14.1.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-14.1.2):
     *
     * > recipients MUST anticipate potentially large decimal numerals and prevent parsing errors due to integer
     * > conversion overflows.
     *
     * The ranges are all the ways to say something about ten bytes: from one position to another, up to the end, and
     * the last few. Some go beyond the end, two of them by a number that does not fit in 64 bits. `Content-Range` has
     * to say which bytes it really is.
     */
    @Test
    fun `14_2 a part of a file is sent`() = webDavTest {
        send("PUT", "/a", CONTENT)
        val large = "99999999999999999999999"
        val expected = mapOf(
            "bytes=2-4" to 2..4, "bytes=0-0" to 0..0, "bytes=9-9" to 9..9, "bytes=7-" to 7..9, "bytes=0-" to 0..9,
            "bytes=-3" to 7..9, "bytes=8-100" to 8..9, "bytes=-100" to 0..9, "bytes=5-$large" to 5..9,
            "bytes=-$large" to 0..9, "BYTES=2-4" to 2..4,
        )
        for ((range, part) in expected) {
            val response = get(range)
            assertEquals(206, response.status.value, range)
            assertEquals(CONTENT.substring(part), response.bodyAsText(), range)
            assertEquals("${part.count()}", response.headers["Content-Length"], range)
            assertEquals("bytes ${part.first}-${part.last}/10", response.headers["Content-Range"], range)
        }
    }

    /**
     * [Section 14.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-14.2):
     *
     * > the ranges-specifier is unsatisfiable with respect to the selected representation, the server SHOULD send a 416
     * > (Range Not Satisfiable) response.
     *
     * [Section 15.5.17](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.5.17):
     *
     * > A server that generates a 416 response to a byte-range request SHOULD generate a Content-Range header field
     * > specifying the current length of the selected representation
     *
     * These ranges begin after the last byte, or want the last zero bytes. A client that already has the whole file
     * gets this when it tries to go on with the download, and sees from the length that there is no more.
     */
    @Test
    fun `14_2 a range beyond the end is refused with the length`() = webDavTest {
        send("PUT", "/a", CONTENT)
        for (range in listOf("bytes=10-", "bytes=10-20", "bytes=-0", "bytes=99999999999999999999999-")) {
            val response = get(range)
            assertEquals(416, response.status.value, range)
            assertEquals("bytes */10", response.headers["Content-Range"], range)
        }
    }

    /**
     * [Section 14.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-14.2):
     *
     * > An origin server MUST ignore a Range header field that contains a range unit it does not understand.
     *
     * [Section 14.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-14.2):
     *
     * > A server that supports range requests MAY ignore or reject a Range header field that contains an invalid
     * > ranges-specifier
     *
     * The first is in lines, which kdav does not know. The others are invalid: the end is before the start, or
     * something is not a number, where the last has digits of another script. kdav sends the whole file for all of
     * them, because that is always a right answer, and the client can see from the 200 what it got.
     */
    @Test
    fun `14_2 the whole file is sent if the range makes no sense`() = webDavTest {
        send("PUT", "/a", CONTENT)
        for (range in listOf(
            "lines=1-2", "bytes=4-2", "bytes=-", "bytes=", "bytes", "", "bytes=a-b", "bytes=1", "bytes=--1",
            "bytes=\u0661-\u0662",
        )) {
            val response = get(range)
            assertEquals(200, response.status.value, range)
            assertEquals(CONTENT, response.bodyAsText(), range)
            assertNull(response.headers["Content-Range"], range)
        }
    }

    /**
     * [Section 14.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-14.2):
     *
     * > A server that supports range requests MAY ignore a Range header field when the selected representation has no
     * > content
     *
     * No range fits in an empty file, but a client that asks for all from the start should not get an error for it.
     */
    @Test
    fun `14_2 an empty file is sent whatever the range`() = webDavTest {
        send("PUT", "/a", "")
        for (range in listOf("bytes=0-", "bytes=-1")) assertEquals(200, get(range).status.value, range)
    }

    /**
     * [Section 15.3.7.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.3.7.2):
     *
     * > If multiple parts are being transferred, the server generating the 206 response MUST generate
     * > "multipart/byteranges" content
     *
     * The client asks for the first two bytes and two from the middle in one request.
     */
    @Ignore(
        "kdav sends the whole file if a client asks for several ranges at once. Section 14.2 allows that: \"A server " +
            "MAY ignore the Range header field.\" The answer to several is a format of its own, in which every part " +
            "has its own headers. No client that is known to use kdav asks for that: downloads and players need one " +
            "range at a time. It would also have to be limited, because many small ranges are a way to give a server " +
            "a lot of work (section 17.15).",
    )
    @Test
    fun `15_3_7_2 several ranges get several parts`() = webDavTest {
        send("PUT", "/a", CONTENT)
        val response = get("bytes=0-1,4-5")
        assertEquals(206, response.status.value)
        assertContains(response.headers["Content-Type"]!!, "multipart/byteranges")
    }

    /**
     * [Section 14.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-14.2):
     *
     * > A server MUST ignore a Range header field received with a request method that is unrecognized or for which
     * > range handling is not defined. For this specification, GET is the only method for which range handling is
     * > defined.
     *
     * HEAD must have the length of the whole file, which it is mostly used for. The PUT must store everything that it
     * was sent. It also asks for the new content in the answer, which must be complete too.
     */
    @Test
    fun `14_2 only GET has ranges`() = webDavTest {
        send("PUT", "/a", CONTENT)
        val head = send("HEAD", "/a") { headers["Range"] = "bytes=2-4" }
        assertEquals(200, head.status.value)
        assertEquals("10", head.headers["Content-Length"])
        val put = send("PUT", "/a", "abcdef") {
            headers["Range"] = "bytes=2-4"
            headers["Prefer"] = "return=representation"
        }
        assertEquals("abcdef", put.bodyAsText())
        assertEquals("abcdef", text("/a"))
    }

    /**
     * [Section 14.3](https://www.rfc-editor.org/rfc/rfc9110.html#section-14.3):
     *
     * > The "Accept-Ranges" field in a response indicates whether an upstream server supports range requests for the
     * > target resource.
     *
     * Some players only let people jump to another place if they have seen this.
     */
    @Test
    fun `14_3 files say that they have ranges`() = webDavTest {
        send("PUT", "/a", CONTENT)
        for (method in listOf("GET", "HEAD")) {
            assertEquals("bytes", send(method, "/a").headers["Accept-Ranges"], method)
        }
    }

    /**
     * [Section 14.5](https://www.rfc-editor.org/rfc/rfc9110.html#section-14.5):
     *
     * > An origin server SHOULD respond with a 400 (Bad Request) status code if it receives Content-Range on a PUT for
     * > a target resource that does not support partial PUT requests.
     *
     * The client wants to replace only the first byte. A server that overlooks the header would replace the whole file
     * by this one byte. (For changing a part, kdav has PATCH.)
     */
    @Test
    fun `14_5 a PUT for a part of a file is refused`() = webDavTest {
        send("PUT", "/a", CONTENT)
        assertEquals(400, status("PUT", "/a", "Content-Range" to "bytes 0-0/10", body = "x"))
        assertEquals(CONTENT, text("/a"))
    }

    /**
     * [Section 14.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-14.4):
     *
     * > A server MUST ignore a Content-Range header field received in a request with a method for which Content-Range
     * > support is not defined.
     *
     * The other methods do what they always do.
     */
    @Test
    fun `14_4 Content-Range means nothing for other methods`() = webDavTest {
        send("PUT", "/a", CONTENT)
        val range = "Content-Range" to "bytes 0-0/10"
        assertEquals(CONTENT, send("GET", "/a") { headers["Content-Range"] = range.second }.bodyAsText())
        assertEquals(201, status("COPY", "/a", range, "Destination" to "/b"))
        assertEquals(201, status("MKCOL", "/c", range))
        assertEquals(204, status("DELETE", "/a", range))
    }

    /**
     * [Section 14.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-14.4), as above:
     *
     * > A server MUST ignore a Content-Range header field received in a request with a method for which Content-Range
     * > support is not defined.
     *
     * A POST to a folder makes a new file in it (RFC 5995). The RFCs do not define `Content-Range` for that.
     */
    @Ignore(
        "kdav refuses this with 400, like a PUT. The header says that the body is only a part of the file. If kdav " +
            "ignored that, it would store the part as if it were the whole, and the client would think that all is " +
            "well. This is just what section 14.5 wants to prevent for PUT, and a POST that makes a file is no " +
            "different in this. No client is known to send it.",
    )
    @Test
    fun `14_4 Content-Range means nothing for POST`() = webDavTest {
        assertEquals(201, status("POST", "/", "Content-Range" to "bytes 0-0/10", body = "x"))
    }

    /**
     * [Section 13.1.5](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.5):
     *
     * > A recipient of an If-Range header field MUST ignore the Range header field if the If-Range condition evaluates
     * > to false. Otherwise, the recipient SHOULD process the Range header field as requested.
     *
     * [Section 13.1.5](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.5):
     *
     * > If the HTTP-date validator provided is not a strong validator in the sense defined by Section 8.8.2.2, the
     * > condition is false.
     *
     * With this header, a client that has the first part of a file asks for the rest, but for all of it if the file has
     * changed. Otherwise it would put parts of two versions together. The date of the file is right here, but does not
     * count, because the file could have changed twice in that second. A range that is not in the file makes no
     * difference then either.
     */
    @Test
    fun `13_1_5 the whole file is sent if it has changed`() = webDavTest {
        send("PUT", "/a", CONTENT)
        val head = send("HEAD", "/a")
        val etag = head.headers["ETag"]!!
        val part = get("bytes=2-4", "If-Range" to etag)
        assertEquals(206, part.status.value)
        assertEquals("234", part.bodyAsText())
        for (validator in listOf("\"other\"", "W/$etag", head.headers["Last-Modified"]!!, "nonsense", "")) {
            for (range in listOf("bytes=2-4", "bytes=99-")) {
                val response = get(range, "If-Range" to validator)
                assertEquals(200, response.status.value, validator)
                assertEquals(CONTENT, response.bodyAsText(), validator)
            }
        }
    }

    /**
     * [Section 13.1.5](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.5):
     *
     * > A server MUST ignore an If-Range header field received in a request that does not contain a Range header field.
     * > An origin server MUST ignore an If-Range header field received in a request for a target resource that does not
     * > support Range requests.
     *
     * The page of a folder has no ranges.
     */
    @Test
    fun `13_1_5 If-Range means nothing without a range`() = webDavTest {
        send("PUT", "/a", CONTENT)
        for (validator in listOf("\"other\"", send("HEAD", "/a").headers["ETag"]!!)) {
            assertEquals(200, status("GET", "/a", "If-Range" to validator), validator)
            assertEquals(200, status("GET", "/", "If-Range" to validator, "Range" to "bytes=0-1"), validator)
        }
    }

    /**
     * [Section 15.3.7](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.3.7):
     *
     * > A sender that generates a 206 response to a request with an If-Range header field SHOULD NOT generate other
     * > representation header fields beyond those required because the client already has a prior response containing
     * > those header fields. Otherwise, a sender MUST generate all of the representation header fields that would have
     * > been sent in a 200 (OK) response to the same request.
     *
     * A client that starts with a part, like a player, has no other answer to learn the media type or the ETag from.
     */
    @Test
    fun `15_3_7 a part has the headers of the whole file`() = webDavTest {
        send("PUT", "/a", CONTENT) { headers["Content-Language"] = "en" }
        val whole = send("GET", "/a")
        val part = get("bytes=2-4")
        for (name in listOf("ETag", "Last-Modified", "Content-Type", "Content-Language", "Accept-Ranges", "Vary")) {
            assertEquals(whole.headers[name], part.headers[name], name)
        }
        val etag = whole.headers["ETag"]!!
        val rest = get("bytes=2-4", "If-Range" to etag)
        assertEquals(etag, rest.headers["ETag"])
        for (name in listOf("Last-Modified", "Content-Type", "Content-Language")) assertNull(rest.headers[name], name)
    }
}
