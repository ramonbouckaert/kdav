package io.bouckaert.kdav.fuse.standards.rfc9110

import io.bouckaert.kdav.compression.Coding
import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.Request
import io.bouckaert.kdav.fuse.TestServer
import io.bouckaert.kdav.fuse.client.Place
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.encoded
import io.bouckaert.kdav.fuse.readText
import io.ktor.http.Headers
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** How the client compresses what it sends, and what it does with compressed answers (RFC 9110). */
class CodingTest {
    private val both = listOf(Coding.Zstd, Coding.Gzip)

    /** What a client can know, with the one that it uses then. */
    private val known = mapOf(both to Coding.Zstd, listOf(Coding.Gzip) to Coding.Gzip, emptyList<Coding>() to null)

    /** Says that it can compress in both ways, and answers everything else with what [answer] returns. */
    private fun server(answer: (Request) -> ByteArray) = FakeServer { request, response ->
        response.write(
            if (request.method != "OPTIONS") answer(request)
            else FakeServer.text(
                FakeServer.empty(
                    200, "DAV: 1, sabredav-partialupdate", "Accept-Ranges: bytes, kdav-zstd, kdav-gzip",
                    "Accept-Encoding: zstd, gzip",
                ),
            ),
        )
        true
    }

    private fun FakeServer.client(codings: List<Coding> = both) =
        WebDavClient(url, codings = codings).apply { assertTrue(learnFeatures()) }

    /** An answer with this [body], which can be compressed. */
    private fun answer(status: String, headers: String, body: ByteArray): ByteArray =
        FakeServer.text("HTTP/1.1 $status\n${headers}Content-Length: ${body.size}\n\n") + body

    private fun part(range: String, body: ByteArray, headers: String = "") =
        answer("206 Partial Content", "Content-Range: $range\nETag: \"e\"\n$headers", body)

    /** What the client has said in all requests with this [method]. */
    private fun FakeServer.all(method: String, header: String) =
        requests.filter { it.method == method }.map { it[header] }

    private val list = FakeServer.multiStatus(
        FakeServer.resource("/", FakeServer.COLLECTION), FakeServer.resource("/a"), FakeServer.resource("/b"),
    ).substringAfter("\n\n")

    /** The names in the first folder, which itself has an empty one. */
    private fun WebDavClient.names() = mutableListOf<String>().also { names -> list("/") { name, _ -> names += name } }

    /**
     * [Section 12.5.3](https://www.rfc-editor.org/rfc/rfc9110.html#section-12.5.3):
     *
     * > If no Accept-Encoding header field is in the request, any content coding is considered acceptable by the user
     * > agent.
     *
     * > An "identity" token is used as a synonym for "no encoding" in order to communicate when no encoding is
     * > preferred.
     *
     * Only the list of a folder can be so long that it matters. The parts of files say in another way how they are
     * compressed. So the client has to say for everything else that it wants it as it is.
     */
    @Test
    fun `12_5_3 every request says what the answer can be compressed with`() {
        for (codings in known.keys) {
            val headers = CopyOnWriteArrayList<Pair<String?, String?>>()
            val record = { sent: Headers -> headers += sent["Depth"] to sent["Accept-Encoding"] }
            TestServer(onCall = { record(it.request.headers) }).use {
                val client = it.client(codings)
                client.create("/a")
                client.write("/a", Place.End, ByteBuffer.wrap("hello".toByteArray()), null)
                assertEquals("hello", client.readText("/a"))
                assertEquals(listOf("", "a"), client.names())
                client.setExecutable("/a", true)
                client.quota()
                client.delete("/a")
            }
            val (lists, others) = headers.partition { it.first == "1" }
            val accepted = codings.joinToString { it.label }.ifEmpty { "identity" }
            assertEquals(listOf<String?>(accepted), lists.map { it.second })
            assertEquals(setOf<String?>("identity"), others.map { it.second }.toSet())
        }
    }

    /**
     * [Section 8.4.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.4.1):
     *
     * > All content codings are case-insensitive
     *
     * [Section 8.4.1.3](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.4.1.3):
     *
     * > A recipient SHOULD consider "x-gzip" to be equivalent to "gzip".
     *
     * A folder has the same files in it, whatever the server calls the way to compress them. It can also not compress
     * them, and say so, although it should not.
     */
    @Test
    fun `8_4_1 a list is the same however it is compressed`() {
        val sent = mapOf(
            "zstd" to Coding.Zstd.encoded(list), "ZSTD" to Coding.Zstd.encoded(list),
            "gzip" to Coding.Gzip.encoded(list), "X-Gzip" to Coding.Gzip.encoded(list),
            "identity" to list.toByteArray(), "" to list.toByteArray(),
        )
        for ((coding, body) in sent) {
            server { answer("207 Multi-Status", "Content-Encoding: $coding\n", body) }.use {
                assertEquals(listOf("", "a", "b"), it.client().names(), coding)
            }
        }
    }

    /**
     * [Section 8.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.4):
     *
     * > If one or more encodings have been applied to a representation, the sender that applied the encodings MUST
     * > generate a Content-Encoding header field that lists the content codings in the order in which they were
     * > applied.
     *
     * The server, or something on the way, has used what the client has not asked for. It must not take that for a list
     * or a file. Another answer to the same question would not be better.
     */
    @Test
    fun `8_4 what is compressed in an unknown way is an error`() {
        for (coding in listOf("br", "gzip, zstd", "gzip, gzip")) {
            server { answer("207 Multi-Status", "Content-Encoding: $coding\n", list.toByteArray()) }.use {
                val client = it.client()
                assertFailsWith<IOException>(coding) { client.names() }
                assertFailsWith<IOException>(coding) { client.setExecutable("/a", true) }
                assertEquals(3, it.requests.size)
            }
        }
        val whole = "Content-Encoding: gzip\n"
        for (range in listOf("bytes 0-4/5", "kdav-zstd 0-4/5")) {
            server { part(range, "hello".toByteArray(), whole) }.use {
                assertFailsWith<IOException>(range) { it.client().readText("/a") }
                assertEquals(1, it.all("GET", "Range").size)
            }
        }
    }

    /**
     * [Section 6.1](https://www.rfc-editor.org/rfc/rfc9112.html#section-6.1) of RFC 9112 is about answers that are cut
     * off, which the client notices by their length. With compression, that can be right although something is missing:
     * the server had to stop, and what it had sent so far was complete for HTTP. A folder must not look as if it had
     * only some of its files.
     */
    @Test
    fun `8_4 a compressed list without its end is an error`() {
        for (coding in both) {
            val body = coding.encoded(list)
            for (length in listOf(0, body.size / 2, body.size - 1)) {
                val headers = "Content-Encoding: ${coding.label}\n"
                server { answer("207 Multi-Status", headers, body.copyOf(length)) }.use {
                    assertFailsWith<IOException>("$coding $length") { it.client().names() }
                }
            }
        }
    }

    /**
     * [Section 14.3](https://www.rfc-editor.org/rfc/rfc9110.html#section-14.3):
     *
     * > The "Accept-Ranges" field in a response indicates whether an upstream server supports range requests for the
     * > target resource.
     *
     * [Section 14.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-14.1):
     *
     * > This general notion of a "range unit" is used in the Accept-Ranges (Section 14.3) response header field to
     * > advertise support for range requests, the Range (Section 14.2) request header field to delineate the parts of a
     * > representation that are requested, and the Content-Range (Section 14.4) header field to describe which part of
     * > a representation is being transferred.
     *
     * kdav has units of its own, with which a part is sent compressed. The client uses the best that both have, and
     * the usual one if there is none. The numbers are those of the file, so it can go on where a part ends. The server
     * may also send a part as it is, and says so with the usual unit.
     */
    @Test
    fun `14_1 and 14_3 parts of files come compressed if the server can do that`() {
        val text = "0123456789".repeat(1000)
        for ((codings, best) in known) {
            val unit = best?.rangeUnit ?: "bytes"
            server { request ->
                val first = request["Range"]!!.substringAfter('=').substringBefore('-').toInt()
                val part = text.substring(first, minOf(first + 4000, text.length))
                // The last part is so small that compressing it would not be worth it.
                val coding = best.takeIf { first < 8000 }
                val range = "${coding?.rangeUnit ?: "bytes"} $first-${first + part.length - 1}/${text.length}"
                part(range, coding?.encoded(part) ?: part.toByteArray())
            }.use {
                assertEquals(text, it.client(codings).readText("/a", size = 20_000), unit)
                assertEquals(listOf("$unit=0-19999", "$unit=4000-19999", "$unit=8000-19999"), it.all("GET", "Range"))
            }
        }
    }

    /**
     * [Section 14.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-14.4):
     *
     * > If a 206 (Partial Content) response contains a Content-Range header field with a range unit (Section 14.1) that
     * > the recipient does not understand, the recipient MUST NOT attempt to recombine it with a stored representation.
     *
     * Neither must the client use a part that is damaged, or has more or less in it than the server says. In all these
     * cases, the next answer would be the same, so it does not ask again.
     */
    @Test
    fun `14_4 a compressed part is only used if it is right`() {
        for (coding in both) {
            val unit = coding.rangeUnit
            val hello = coding.encoded("hello")
            val wrong = mapOf(
                "another unit" to part("${both.single { it != coding }.rangeUnit} 0-4/5", hello),
                "not compressed" to part("$unit 0-4/5", "hello".toByteArray()),
                "another place" to part("$unit 1-5/6", hello),
                "too much" to part("$unit 0-3/4", hello),
                "more than was asked for" to part("$unit 0-200/500", coding.encoded("x".repeat(201))),
                "too little" to part("$unit 0-5/6", hello),
                "nothing" to part("$unit 0-4/5", ByteArray(0)),
                "no end" to part("$unit 0-4/5", hello.copyOf(hello.size - 1)),
                "more after the end" to part("$unit 0-4/5", hello + 1),
            )
            for ((what, answer) in wrong) server { answer }.use {
                assertFailsWith<IOException>("$coding $what") { it.client(listOf(coding)).readText("/a") }
                assertEquals(listOf<String?>("$unit=0-99"), it.all("GET", "Range"), "$coding $what")
            }
            // This is just as much as there is room for, and then the end comes on its own.
            server { part("$unit 0-99/500", coding.encoded("x".repeat(100))) }.use {
                assertEquals("x".repeat(100), it.client(listOf(coding)).readText("/a"))
            }
        }
    }

    /**
     * [Section 14.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-14.2):
     *
     * > An origin server MUST ignore a Range header field that contains a range unit it does not understand. A proxy
     * > MAY discard a Range header field that contains a range unit it does not understand.
     *
     * The server was replaced by an older one while the files were in use, or there is a proxy that knows better. Then
     * the client gets all of the file, or a 416 that is not about the unit. It does not read that, asks for the usual
     * bytes, and remembers this.
     */
    @Test
    fun `14_2 the client goes on without compression if the server does not know the unit`() {
        val refusals = listOf(
            "HTTP/1.1 200 OK\nContent-Length: 5\n\nhello", "HTTP/1.1 200 OK\nContent-Length: 5000000\n\nhello",
            FakeServer.empty(416), FakeServer.empty(416, "Content-Range: bytes */5"),
        )
        for (refusal in refusals) server {
            if (it["Range"]!!.startsWith("bytes=")) part("bytes 0-4/5", "hello".toByteArray())
            else FakeServer.text(refusal)
        }.use {
            val client = it.client()
            assertEquals("hello", client.readText("/a"))
            assertEquals("hello", client.readText("/a"))
            assertEquals(listOf<String?>("kdav-zstd=0-99", "bytes=0-99", "bytes=0-99"), it.all("GET", "Range"))
        }
        // Whoever knows the unit says the same with it, and then there is only nothing left to read.
        server { FakeServer.text(FakeServer.empty(416, "Content-Range: kdav-zstd */5")) }.use {
            assertEquals("", it.client().readText("/a"))
            assertEquals(1, it.all("GET", "Range").size)
        }
        server { FakeServer.text("HTTP/1.1 200 OK\nContent-Length: 0\n\n") }.use {
            assertEquals("", it.client().readText("/a"))
            assertEquals(1, it.all("GET", "Range").size)
        }
    }

    /**
     * [Section 12.5.3](https://www.rfc-editor.org/rfc/rfc9110.html#section-12.5.3):
     *
     * > However, the header field can also be used to indicate to clients that content codings are supported in order
     * > to optimize future interactions.
     *
     * [Section 15.5.16](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.5.16):
     *
     * > The 415 (Unsupported Media Type) status code indicates that the origin server is refusing to service the
     * > request because the content is in a format not supported by this method on the target resource.
     *
     * What programs write is compressed as the server has said, both when it is a part of a file and when all of a file
     * has to be sent back to make it shorter. If the server refuses that nevertheless, nothing may be lost: the client
     * sends the same without compression, and what comes next too.
     */
    @Test
    fun `12_5_3 and 15_5_16 the client sends without compression what the server refuses`() {
        val text = "0123456789".repeat(1000)
        for ((codings, best) in known) {
            for (refuses in listOf(false, true)) for (shortens in listOf(false, true)) {
                val sent = CopyOnWriteArrayList<String?>()
                var coding: String? = null
                TestServer(onCall = { coding = it.request.headers["Content-Encoding"] }).use { server ->
                    val file = server.directory.resolve("a").apply { writeText(text) }
                    val client = server.client(codings)
                    val etag = client.find("/a").etag!!
                    server.intercept = { request ->
                        if (request.startsWith("P") && !request.startsWith("PROP")) sent += coding
                        if (refuses && coding != null) 415 else null
                    }
                    val memory = ByteBuffer.allocate(10_000)
                    val more = ByteBuffer.wrap(text.toByteArray())
                    val next = if (shortens) client.shorten("/a", 5000, etag)
                    else client.write("/a", Place.End, more, etag, memory)
                    client.write("/a", Place.End, more, next.etag, memory)
                    assertEquals((if (shortens) text.take(5000) else text + text) + text, file.readText())
                    val label = best?.label
                    assertEquals(if (refuses && best != null) listOf(label, null, null) else listOf(label, label), sent)
                }
            }
        }
    }

    /**
     * [Section 15.5.16](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.5.16):
     *
     * > The format problem might be due to the request's indicated Content-Type or Content-Encoding, or as a result of
     * > inspecting the data directly.
     *
     * If the server does not want it without compression either, that was not the reason, and the program is told.
     */
    @Test
    fun `15_5_16 a refusal for another reason is an error`() = server { FakeServer.text(FakeServer.empty(415)) }.use {
        val client = it.client()
        val content = ByteBuffer.allocate(5000)
        assertFailsWith<IOException> { client.write("/a", Place.End, content, null, ByteBuffer.allocate(5000)) }
        assertEquals(listOf("zstd", null), it.all("PATCH", "Content-Encoding"))
        assertFailsWith<IOException> { client.write("/a", Place.End, content, null, ByteBuffer.allocate(5000)) }
        assertNull(it.requests.last()["Content-Encoding"])
        assertEquals(3, it.all("PATCH", "Content-Encoding").size)
    }
}
