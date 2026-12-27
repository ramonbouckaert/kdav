package io.bouckaert.kdav.fuse.standards.rfc9110

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.Request
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.readText
import java.io.IOException
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Parts of files (RFC 9110 sections 14 and 15.3.7), which is all that the client ever asks for. */
class RangeTest {
    /** The answer with a part of a file, with this [range] in it and the [content]. */
    private fun part(range: String, content: String, etag: String = "\"e\"") = "HTTP/1.1 206 Partial Content\n" +
        "Content-Range: $range\nETag: $etag\nContent-Length: ${content.length}\n\n$content"

    /** The first and the last byte that a request asks for. */
    private val Request.range: IntRange
        get() {
            val (first, last) = this["Range"]!!.removePrefix("bytes=").split('-')
            return first.toInt()..last.toInt()
        }

    /**
     * [Section 14.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-14.2):
     *
     * > A server MAY ignore the Range header field.
     *
     * Then the client gets all of the file, and would have to look for its part there.
     */
    @Ignore(
        "kdav never does this. The kernel asks for files in parts of at most 1 MiB, so with such a server a file of " +
            "1 GiB would be sent a thousand times, and half of it thrown away each time. It would seem to work, but " +
            "take hours. An error says at once that something, perhaps a proxy, does not work with kdav-fuse. A file " +
            "without any content is the exception, because no part of it can be asked for.",
    )
    @Test
    fun `14_2 a server can send all of a file instead of a part`() =
        FakeServer.always("HTTP/1.1 200 OK\nContent-Length: 5\n\nhello").use {
            assertEquals("hel", WebDavClient(it.url).readText("/a", size = 3))
        }

    /**
     * [Section 14.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-14.2) and [section
     * 15.3.7](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.3.7):
     *
     * > In some cases, it may only be possible (or efficient) to send a portion of the requested ranges first, while
     * > expecting the client to re-request the remaining portions later if they are still desired
     *
     * > A client MUST inspect a 206 response's Content-Type and Content-Range field(s) to determine what parts are
     * > enclosed and whether additional requests are needed.
     *
     * This server never sends more than two bytes. A program for which that is not enough would take it for the end of
     * the file. So the client has to ask for the rest, of the same version, until it knows that nothing is left.
     */
    @Test
    fun `14_2 and 15_3_7 the client asks for the rest if the server sends less`() = FakeServer.answering {
        val start = it.range.first
        val last = minOf(start + 1, it.range.last, 4)
        part("bytes $start-$last/5", "hello".substring(start..last))
    }.use {
        assertEquals("hello", WebDavClient(it.url).readText("/a", size = 100))
        assertEquals(listOf(0..99, 2..99, 4..99), it.requests.map { sent -> sent.range })
        assertEquals(listOf(null, "\"e\"", "\"e\""), it.requests.map { sent -> sent["If-Match"] })
        it.requests.clear()
        assertEquals("hel", WebDavClient(it.url).readText("/a", size = 3))
        assertEquals(listOf(0..2, 2..2), it.requests.map { sent -> sent.range })
    }

    /**
     * [Section 14.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-14.4):
     *
     * > If a 206 (Partial Content) response contains a Content-Range header field with a range unit (Section 14.1) that
     * > the recipient does not understand, the recipient MUST NOT attempt to recombine it with a stored representation.
     *
     * > A Content-Range field value is invalid if it contains a range-resp that has a last-pos value less than its
     * > first-pos value, or a complete-length value less than or equal to its last-pos value. The recipient of an
     * > invalid Content-Range MUST NOT attempt to recombine the received content with a stored representation.
     *
     * The program puts the parts together, so the client must not give it any that could be from somewhere else.
     */
    @Test
    fun `14_4 a part from a place that is not clear is not used`() {
        for (range in listOf(
            "lines 0-4/5", "bytes 4-0/5", "bytes 0-4/4", "bytes 0-4/3", "bytes 0-4", "bytes 0-/5", "bytes=0-4/5", "",
        )) {
            FakeServer.always(part(range, "hello")).use {
                assertFailsWith<IOException>(range) { WebDavClient(it.url).readText("/a") }
                assertEquals(1, it.requests.size, range)
            }
        }
    }

    /**
     * [Section 14.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-14.4):
     *
     * > An asterisk character ("\*") in place of the complete-length indicates that the representation length was
     * > unknown when the header field was generated.
     *
     * Then the client cannot know whether this was the end, and has to ask. The server answers that nothing is there.
     */
    @Test
    fun `14_4 a server does not have to know how long a file is`() = FakeServer.answering {
        if (it.range.first == 0) part("bytes 0-4/*", "hello") else FakeServer.empty(416)
    }.use {
        assertEquals("hello", WebDavClient(it.url).readText("/a"))
        assertEquals(listOf(0..99, 5..99), it.requests.map { sent -> sent.range })
    }

    /**
     * [Section 15.3.7.3](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.3.7.3):
     *
     * > These ranges can only be safely combined if they all have in common the same strong validator
     *
     * The server sends two bytes at a time, and the file changes in between. A cache on the way does not know
     * `If-Match`, so the second part arrives, but has another ETag, a weak one, or none. The program must not get
     * something that has never been in the file.
     */
    @Test
    fun `15_3_7_3 only parts of the same version are put together`() {
        for ((first, second) in listOf("\"a\"" to "\"b\"", "W/\"a\"" to "W/\"a\"", "\"a\"" to "W/\"a\"", "" to "")) {
            FakeServer.answering {
                if (it.range.first == 0) part("bytes 0-1/4", "ab", first) else part("bytes 2-3/4", "cd", second)
            }.use {
                assertFailsWith<IOException>("$first $second") { WebDavClient(it.url).readText("/a") }
            }
        }
    }

    /**
     * [Section 15.5.17](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.5.17):
     *
     * > The 416 (Range Not Satisfiable) status code indicates that the set of ranges in the request's Range header
     * > field (Section 14.2) has been rejected either because none of the requested ranges are satisfiable or because
     * > the client has requested an excessive number of small or overlapping ranges
     *
     * The client never asks for more than one, so it must be the first reason. A program that reads until nothing comes
     * anymore does this with every file. For it, that is the end and no error.
     */
    @Test
    fun `15_5_17 after the end there is nothing`() = FakeServer.always(FakeServer.empty(416)).use {
        assertEquals("", WebDavClient(it.url).readText("/a"))
    }
}
