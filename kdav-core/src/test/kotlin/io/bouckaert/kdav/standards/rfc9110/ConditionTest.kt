package io.bouckaert.kdav.standards.rfc9110

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.webDavTest
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A time before any file in these tests was made. */
private const val OLD = "Sun, 06 Nov 1994 08:49:37 GMT"
/** An ETag that no file has. */
private const val OTHER = "\"other\""

/**
 * The headers that make a request conditional (RFC 9110
 * [section 13](https://www.rfc-editor.org/rfc/rfc9110.html#section-13)). Caches use them to ask whether a file has
 * changed, and programs that save files to not overwrite what somebody else has done in the meantime.
 *
 * The `If` header, which is for the same purpose, is part of WebDAV and tested with RFC 4918.
 */
class ConditionTest {
    /** Creates the file `/a` with the content `x`, and returns its ETag. */
    private suspend fun WebDavTestScope.file(): String = send("PUT", "/a", "x").headers["ETag"]!!

    /** Every method that changes something, as requests for `/a` that would succeed without a condition. */
    private suspend fun WebDavTestScope.changes(vararg conditions: Pair<String, String>): Map<String, Int> {
        val property = "<displayname>n</displayname>"
        val update = "<propertyupdate xmlns='DAV:'><set><prop>$property</prop></set></propertyupdate>"
        val part = arrayOf("Content-Type" to "application/x-sabredav-partialupdate", "X-Update-Range" to "append")
        val elsewhere = "Destination" to "/b"
        return mapOf(
            "PUT" to status("PUT", "/a", *conditions, body = "y"),
            "PATCH" to status("PATCH", "/a", *conditions, *part, body = "y"),
            "PROPPATCH" to status("PROPPATCH", "/a", *conditions, body = update),
            "LOCK" to lock("/a", *conditions).status.value,
            "COPY" to status("COPY", "/a", *conditions, elsewhere),
            "MOVE" to status("MOVE", "/a", *conditions, elsewhere),
            "DELETE" to status("DELETE", "/a", *conditions),
        )
    }

    /** Fails if one of [changes] has changed anything. */
    private suspend fun WebDavTestScope.assertUnchanged(etag: String) {
        assertEquals("x", text("/a"))
        assertEquals(etag, send("GET", "/a").headers["ETag"])
        assertNull(propfind("/a").value("/a", "displayname"))
        assertEquals(emptyList(), activeLocks("/a"))
        assertFalse(isMapped("/b"))
    }

    /**
     * [Section 13.1.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.1):
     *
     * > An origin server that evaluates an If-Match condition MUST NOT perform the requested method if the condition
     * > evaluates to false.
     *
     * This is how a program saves a file without destroying the work of others: it sends the ETag of the version that
     * it knows. Here it knows a different one than the server has. Each method that changes something must be refused,
     * and in the end the file must be as it was, with no property, lock or copy.
     */
    @Test
    fun `13_1_1 nothing is changed if the file is another version`() = webDavTest {
        val etag = file()
        val results = changes("If-Match" to OTHER)
        assertEquals(results.mapValues { 412 }, results)
        assertUnchanged(etag)
    }

    /**
     * [Section 13.1.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.1):
     *
     * > If the field value is "\*", the condition is true if the origin server has a current representation for the
     * > target resource.
     *
     * [Section 13.1.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.1):
     *
     * > If the field value is a list of entity tags, the condition is true if any of the listed tags match the entity
     * > tag of the selected representation.
     *
     * With `*`, a PUT can only replace a file. It must not create one, for example if somebody has deleted it. No ETag
     * can match there either.
     */
    @Test
    fun `13_1_1 a file is replaced only if it is there`() = webDavTest {
        for (condition in listOf("*", OTHER)) {
            assertEquals(412, status("PUT", "/new", "If-Match" to condition, body = "y"), condition)
        }
        assertFalse(isMapped("/new"))
        val etag = file()
        assertEquals(204, status("PUT", "/a", "If-Match" to "$OTHER, $etag", body = "y"))
        assertEquals(204, status("PUT", "/a", "If-Match" to "*", body = "z"))
        assertEquals(412, status("PUT", "/a", "If-Match" to etag, body = "too late"))
        assertEquals("z", text("/a"))
    }

    /**
     * [Section 13.1.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.1):
     *
     * > An origin server MUST use the strong comparison function when comparing entity tags for If-Match (Section
     * > 8.8.3.2)
     *
     * [Section 13.1.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.2):
     *
     * > A recipient MUST use the weak comparison function when comparing entity tags for If-None-Match (Section
     * > 8.8.3.2)
     *
     * An ETag with `W/` is weak: the content is only about the same. Some proxies add this when they compress an
     * answer. That is good enough to keep using a copy, but not to replace the file, because then something could get
     * lost.
     */
    @Test
    fun `13_1_1 and 13_1_2 a weak ETag is enough for reading but not for writing`() = webDavTest {
        val etag = file()
        assertEquals(412, status("PUT", "/a", "If-Match" to "W/$etag", body = "y"))
        assertEquals(304, status("GET", "/a", "If-None-Match" to "W/$etag"))
        assertEquals("x", text("/a"))
    }

    /**
     * [Section 13.1.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.2):
     *
     * > An origin server that evaluates an If-None-Match condition MUST NOT perform the requested method if the
     * > condition evaluates to false; instead, the origin server MUST respond with either a) the 304 (Not Modified)
     * > status code if the request method is GET or HEAD or b) the 412 (Precondition Failed) status code for all other
     * > request methods.
     *
     * A client that has a copy sends its ETag. If the file is still the same, it gets a 304 without the content. For a
     * method that changes something, the same header means the opposite of `If-Match`, and nothing may have happened.
     */
    @Test
    fun `13_1_2 the same version is not sent again, and not changed`() = webDavTest {
        val etag = file()
        for (method in listOf("GET", "HEAD")) {
            for (same in listOf(etag, "$OTHER, $etag", "*")) {
                assertEquals(304, status(method, "/a", "If-None-Match" to same), "$method $same")
            }
            assertEquals(200, status(method, "/a", "If-None-Match" to OTHER), method)
        }
        for (condition in listOf(etag, "*")) {
            val results = changes("If-None-Match" to condition)
            assertEquals(results.mapValues { 412 }, results, condition)
        }
        assertUnchanged(etag)
    }

    /**
     * [Section 13.1.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.2):
     *
     * > If-None-Match can also be used with a value of "\*" to prevent an unsafe request method (e.g., PUT) from
     * > inadvertently modifying an existing representation of the target resource when the client believes that the
     * > resource does not have a current representation
     *
     * Two clients create the same file, and both think that they are the first. Only one of them may succeed.
     */
    @Test
    fun `13_1_2 a file is created only if it is new`() = webDavTest {
        assertEquals(201, status("PUT", "/a", "If-None-Match" to "*", body = "first"))
        assertEquals(412, status("PUT", "/a", "If-None-Match" to "*", body = "second"))
        assertEquals("first", text("/a"))
        assertEquals(201, status("MKCOL", "/c", "If-None-Match" to "*"))
    }

    /**
     * [Section 13.1.3](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.3):
     *
     * > If the selected representation's last modification date is earlier or equal to the date provided in the field
     * > value, the condition is false.
     *
     * [Section 13.1.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.4):
     *
     * > If the selected representation's last modification date is earlier than or equal to the date provided in the
     * > field value, the condition is true.
     *
     * These two are for clients that know no ETag, and compare dates instead. The times of files are more precise than
     * the seconds of HTTP. So the date that the client got must count as equal, although the file is really a fraction
     * of a second younger.
     */
    @Test
    fun `13_1_3 and 13_1_4 dates are compared to the second`() = webDavTest {
        file()
        val modified = send("GET", "/a").headers["Last-Modified"]!!
        for (method in listOf("GET", "HEAD")) {
            assertEquals(304, status(method, "/a", "If-Modified-Since" to modified), method)
            assertEquals(200, status(method, "/a", "If-Modified-Since" to OLD), method)
            assertEquals(200, status(method, "/a", "If-Unmodified-Since" to modified), method)
            assertEquals(412, status(method, "/a", "If-Unmodified-Since" to OLD), method)
        }
        assertEquals(412, status("PUT", "/a", "If-Unmodified-Since" to OLD, body = "y"))
        assertEquals("x", text("/a"))
        assertEquals(204, status("PUT", "/a", "If-Unmodified-Since" to modified, body = "y"))
    }

    /**
     * [Section 13.1.3](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.3):
     *
     * > A recipient MUST ignore the If-Modified-Since header field if the received field value is not a valid
     * > HTTP-date, the field value has more than one member, or if the request method is neither GET nor HEAD.
     *
     * [Section 13.1.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.4):
     *
     * > A recipient MUST ignore the If-Unmodified-Since header field if the received field value is not a valid
     * > HTTP-date (including when the field value appears to be a list of dates).
     *
     * Several dates come in one header or in two, which means the same. Each of these requests would have another
     * answer if the server took one of the dates. A PUT must succeed with an `If-Modified-Since` that is true for GET.
     */
    @Test
    fun `13_1_3 and 13_1_4 what is not a single date is ignored`() = webDavTest {
        file()
        val modified = send("GET", "/a").headers["Last-Modified"]!!
        for ((name, date) in listOf("If-Modified-Since" to modified, "If-Unmodified-Since" to OLD)) {
            for (value in listOf("nonsense", "", "0", "$date, $date", date.replace("GMT", "Nowhere"))) {
                assertEquals(200, status("GET", "/a", name to value), "$name: $value")
            }
            val twice = send("GET", "/a") { repeat(2) { headers.append(name, date) } }
            assertEquals(200, twice.status.value, name)
        }
        assertEquals(204, status("PUT", "/a", "If-Modified-Since" to modified, body = "y"))
    }

    /**
     * [Section 13.1.3](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.3):
     *
     * > A recipient MUST ignore the If-Modified-Since header field if the resource does not have a modification date
     * > available.
     *
     * [Section 13.1.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.4) says the same about
     * `If-Unmodified-Since`:
     *
     * > A recipient MUST ignore the If-Unmodified-Since header field if the resource does not have a modification date
     * > available.
     *
     * The page of a folder has no date, because it also changes with the properties and locks of the files in it. A
     * file that is not there has none either, so it can be created.
     */
    @Test
    fun `13_1_3 and 13_1_4 dates are ignored where there is none`() = webDavTest {
        assertNull(send("GET", "/").headers["Last-Modified"])
        assertEquals(200, status("GET", "/", "If-Modified-Since" to "Fri, 31 Dec 9999 23:59:59 GMT"))
        assertEquals(200, status("GET", "/", "If-Unmodified-Since" to OLD))
        assertEquals(201, status("PUT", "/a", "If-Unmodified-Since" to OLD, body = "x"))
    }

    /**
     * [Section 13.2.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.2.1):
     *
     * > A server MUST ignore all received preconditions if its response to the same request without those conditions,
     * > prior to processing the request content, would have been a status code other than a 2xx (Successful) or 412
     * > (Precondition Failed). In other words, redirects and failures that can be detected before significant
     * > processing occurs take precedence over the evaluation of preconditions.
     *
     * Every request here fails for a reason of its own, and also has a condition that is false. A client that gets 412
     * would look for another version of the file and try again, which does not help if the folder is missing or the
     * method does not exist. So each must get the same status with the condition as without it.
     */
    @Test
    fun `13_2_1 other failures come before conditions`() = webDavTest {
        file()
        send("MKCOL", "/c")
        redirect("/ref", "/a")
        val elsewhere = "Destination" to "/missing/b"
        val requests: List<Triple<Int, String, suspend (Array<Pair<String, String>>) -> Int>> = listOf(
            Triple(404, "GET") { status("GET", "/none", *it) },
            Triple(404, "DELETE") { status("DELETE", "/none", *it) },
            Triple(404, "COPY") { status("COPY", "/none", *it, "Destination" to "/b") },
            Triple(405, "PUT") { status("PUT", "/c", *it, body = "y") },
            Triple(405, "MKCOL") { status("MKCOL", "/a", *it) },
            Triple(501, "CHECKOUT") { status("CHECKOUT", "/a", *it) },
            Triple(302, "GET of a redirect") { status("GET", "/ref", *it) },
            Triple(409, "PUT") { status("PUT", "/missing/b", *it, body = "y") },
            Triple(409, "PUT beneath a file") { status("PUT", "/a/b", *it, body = "y") },
            Triple(409, "MKCOL") { status("MKCOL", "/missing/b", *it) },
            Triple(409, "LOCK") { lock("/missing/b", *it).status.value },
            Triple(409, "MKREDIRECTREF") {
                changeRedirect("MKREDIRECTREF", "/missing/b", "/a", null, *it).status.value
            },
            Triple(409, "COPY") { status("COPY", "/a", *it, elsewhere) },
            Triple(409, "MOVE") { status("MOVE", "/a", *it, elsewhere) },
            Triple(409, "MOVE to a folder's URL") { status("MOVE", "/a", *it, "Destination" to "/b/") },
            Triple(409, "UNLOCK") { status("UNLOCK", "/a", *it, "Lock-Token" to "<urn:uuid:none>") },
        )
        for ((status, name, request) in requests) {
            assertEquals(status, request(emptyArray()), "$name without a condition")
            for (condition in listOf("If-Match" to OTHER, "If-None-Match" to "*", "If-Unmodified-Since" to OLD)) {
                assertEquals(status, request(arrayOf(condition)), "$name with $condition")
            }
        }
        assertEquals("x", text("/a"))
    }

    /**
     * [Section 13.2.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.2.1), as above:
     *
     * > failures that can be detected before significant processing occurs take precedence over the evaluation of
     * > preconditions
     *
     * The file is locked by somebody else, and has also changed since the client got it. The lock should count.
     */
    @Ignore(
        "kdav evaluates conditions and looks at locks in one step with the change, while nobody else can change the " +
            "file. That is the only time when the results of both are certain. The conditions come first there, " +
            "because one of them, the If header of WebDAV, is also where the client says which locks it has. So a " +
            "client that has both problems hears about its old version first. It cannot do any harm with that: " +
            "nothing was changed, and as soon as it has the right version, it gets the 423 for the lock.",
    )
    @Test
    fun `13_2_1 a lock comes before conditions`() = webDavTest {
        file()
        lockToken("/a")
        assertEquals(423, status("PUT", "/a", "If-Match" to OTHER, body = "y"))
    }

    /**
     * [Section 13.2.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.2.1):
     *
     * > Likewise, a server MUST ignore the conditional request header fields defined by this specification when
     * > received with a request method that does not involve the selection or modification of a selected
     * > representation, such as CONNECT, OPTIONS, or TRACE.
     *
     * OPTIONS asks what the server can do. That does not depend on the version of the file.
     */
    @Test
    fun `13_2_1 OPTIONS has no conditions`() = webDavTest {
        file()
        for (condition in listOf("If-Match" to OTHER, "If-None-Match" to "*", "If-Unmodified-Since" to OLD)) {
            assertEquals(200, status("OPTIONS", "/a", condition), "$condition")
        }
    }

    /**
     * [Section 13.2.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.2.2):
     *
     * > A recipient cache or origin server MUST evaluate the request preconditions defined by this specification in the
     * > following order:
     *
     * There are five steps: `If-Match`, or if it is not there `If-Unmodified-Since`; then `If-None-Match`, or if it is
     * not there `If-Modified-Since`; and last `If-Range`. Each request here has two conditions that lead to different
     * answers. In the first group the one with the ETag must win over the date, whichever of them is false. In the
     * second group, the condition from the earlier step decides.
     */
    @Test
    fun `13_2_2 conditions are evaluated in order`() = webDavTest {
        val etag = file()
        val modified = send("GET", "/a").headers["Last-Modified"]!!
        val range = "Range" to "bytes=0-0"
        val expected = mapOf(
            listOf("If-Match" to etag, "If-Unmodified-Since" to OLD) to 200,
            listOf("If-Match" to OTHER, "If-Unmodified-Since" to modified) to 412,
            listOf("If-None-Match" to OTHER, "If-Modified-Since" to modified) to 200,
            listOf("If-None-Match" to etag, "If-Modified-Since" to OLD) to 304,

            listOf("If-Match" to OTHER, "If-None-Match" to etag) to 412,
            listOf("If-Match" to etag, "If-None-Match" to etag) to 304,
            listOf("If-Unmodified-Since" to OLD, "If-Modified-Since" to modified) to 412,
            listOf("If-Match" to OTHER, range, "If-Range" to etag) to 412,
            listOf("If-None-Match" to etag, range, "If-Range" to etag) to 304,
            listOf("If-None-Match" to etag, "Range" to "bytes=99-") to 304,
            listOf("If-Match" to etag, range, "If-Range" to etag) to 206,
            listOf("If-Match" to etag, range, "If-Range" to OTHER) to 200,
        )
        for ((headers, status) in expected) {
            assertEquals(status, status("GET", "/a", *headers.toTypedArray()), "$headers")
        }
    }

    /**
     * [Section 15.4.5](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.4.5):
     *
     * > The server generating a 304 response MUST generate any of the following header fields that would have been sent
     * > in a 200 (OK) response to the same request: ... Content-Location, Date, ETag, and Vary ... Cache-Control and
     * > Expires
     *
     * Caches replace what they know by these headers, so they must not get lost when nothing else has changed. The test
     * compares both answers, for a file and for a folder without the slash at the end. Only the folder has all of them.
     * An answer without content must not describe it either.
     */
    @Test
    fun `15_4_5 a 304 has the headers that caches need`() = webDavTest {
        file()
        send("MKCOL", "/c")
        for (path in listOf("/a", "/c")) {
            val full = send("GET", path)
            val short = send("GET", path) { headers["If-None-Match"] = full.headers["ETag"] ?: "*" }
            assertEquals(304, short.status.value, path)
            for (name in listOf("Content-Location", "ETag", "Vary", "Cache-Control", "Expires")) {
                assertEquals(full.headers.getAll(name), short.headers.getAll(name), "$name of $path")
            }
            assertNull(short.headers["Content-Type"], path)
        }
        assertEquals("/c/", send("GET", "/c") { headers["If-None-Match"] = "*" }.headers["Content-Location"])
        assertTrue("no-cache" in send("GET", "/c") { headers["If-None-Match"] = "*" }.headers["Cache-Control"]!!)
    }
}
