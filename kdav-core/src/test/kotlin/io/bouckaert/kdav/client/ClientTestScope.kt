package io.bouckaert.kdav.client

import io.bouckaert.kdav.ActiveLock
import io.bouckaert.kdav.Authentication
import io.bouckaert.kdav.MultiStatus
import io.bouckaert.kdav.checkAnswer
import io.bouckaert.kdav.child
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.dav
import io.bouckaert.kdav.decoded
import io.bouckaert.kdav.parseXml
import io.bouckaert.kdav.testStore
import io.bouckaert.kdav.webDav
import io.bouckaert.kdav.withTestDirectory
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import java.io.BufferedInputStream
import java.io.Closeable
import java.net.Socket
import java.nio.file.Path
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Repeats what a real client sends.
 *
 * The requests go over a real connection exactly as they are given here, because clients differ in things that Ktor's
 * own client would decide itself, like how a path is escaped, how a body is sent, and whether there is a
 * `Content-Length`.
 *
 * One scope is one session of a client. The connection stays open between requests if the server allows it, as with
 * real clients. This also finds mistakes that a new connection for each request would hide, such as a part of a body
 * that nobody has read.
 *
 * - `port` is where the server listens
 * - `headers` are sent with every request, like `User-Agent`
 */
class ClientTestScope(
    private val port: Int,
    /** What the server serves. */
    val directory: Path,
    private val headers: List<String>,
) : Closeable {
    /** How the client writes the start of a URL in its `Destination` and `If` headers. */
    val server = "http://localhost:$port"

    /** The open connection, or null if the next request needs a new one. */
    private var connection: Connection? = null

    /**
     * Sends a [request], like `PUT /a.txt`, with the client's usual headers and these. The answer must have this
     * [status]. If it does not, the failure shows the request and the body of the answer.
     */
    fun expect(status: Int, request: String, vararg headers: String, body: String? = null): Answer {
        val answer = send(request, *headers, body = body)
        assertEquals(status, answer.status, "$request: ${answer.text}")
        return answer
    }

    /**
     * Sends a [request] like [expect], with any status.
     *
     * A [body] gets a `Content-Length`, unless one of the [headers] is `Transfer-Encoding: chunked`. With
     * `Expect: 100-continue`, the body is only sent after the server has asked for it, and not at all if the server
     * refuses the request before that. This is what curl does, for example.
     */
    fun send(request: String, vararg headers: String, body: String? = null): Answer {
        val all = listOf("Host: localhost:$port") + this.headers + headers
        val content = body?.toByteArray()
        val isChunked = "Transfer-Encoding: chunked" in all
        val length = if (content == null || isChunked) emptyList() else listOf("Content-Length: ${content.size}")
        val method = request.substringBefore(' ')

        val connection = connection ?: Connection(port).also { connection = it }
        connection.write((listOf("$request HTTP/1.1") + all + length).joinToString("\r\n", postfix = "\r\n\r\n"))
        if ("Expect: 100-continue" in all) {
            val early = connection.read(method)
            if (early.status != 100) return early.also { disconnect() } // the client doesn't send the body
        }
        if (content != null) if (isChunked) connection.writeChunks(content) else connection.write(content)
        val answer = connection.read(method)
        checkAnswer(answer.status, answer::all)
        val coding = answer["Content-Encoding"]
        if (coding != null) {
            // Without that, clients would not know what to do with it, and caches would give it to others.
            val accepted = all.single { it.startsWith("Accept-Encoding: ") }.substringAfter(": ").split(", ")
            assertContains(accepted, coding)
            assertContains(answer.list("Vary"), "Accept-Encoding")
        }
        if (answer["Connection"].equals("close", ignoreCase = true)) disconnect()
        return answer
    }

    /**
     * Sends these [lines] on the open connection, and nothing else. It is for requests that only a broken client sends,
     * or one that does something unusual with the framing of HTTP/1.1.
     */
    fun sendRaw(vararg lines: String): Answer {
        val connection = connection ?: Connection(port).also { connection = it }
        connection.write(lines.joinToString("\r\n"))
        val answer = connection.read(lines.first { it.isNotEmpty() }.substringBefore(' '))
        if (answer["Connection"].equals("close", ignoreCase = true)) disconnect()
        return answer
    }

    /** The next request uses a new connection. */
    fun disconnect() {
        connection?.close()
        connection = null
    }

    override fun close() = disconnect()
}

/** What the server has answered: the [status], the headers and the body as it was [sent]. */
class Answer(val status: Int, private val headers: List<Pair<String, String>>, private val sent: ByteArray) {
    /** The body as the client uses it, not compressed. */
    val body: ByteArray get() = sent.decoded(this["Content-Encoding"])

    /**
     * The values of every header with this [name], in any case. There can be several, for example of
     * `WWW-Authenticate`.
     */
    fun all(name: String): List<String> =
        headers.filter { it.first.equals(name, ignoreCase = true) }.map { it.second }

    /**
     * The value of the header with this [name], or null. The test fails if there are several, because a client might
     * use either of them.
     */
    operator fun get(name: String): String? =
        all(name).also { assertTrue(it.size <= 1, "$name is repeated: $it") }.firstOrNull()

    /** The items of a header whose value is a list, like `Allow`. */
    fun list(name: String): List<String> = all(name).flatMap { it.split(',') }.map { it.trim() }

    /** The body as text. */
    val text: String get() = body.decodeToString()

    /** The body of a 207 response. */
    val multiStatus: MultiStatus get() = MultiStatus(parseXml(body))

    /** The lock that a LOCK made or refreshed. */
    val lock: ActiveLock get() = ActiveLock(parseXml(body).child(dav("lockdiscovery"))!!.childElements.single())

    /**
     * The token of a new lock. Some clients take it from the header, others from the body, so both must have the same
     * one.
     */
    val lockToken: String get() = lock.token.also { assertEquals("<$it>", this["Lock-Token"]) }
}

/**
 * A connection to the server that writes and reads HTTP/1.1 without any library.
 *
 * It knows only what is needed here. An answer that takes longer than ten seconds is a failure.
 */
private class Connection(port: Int) : Closeable {
    private val socket = Socket("127.0.0.1", port).apply { soTimeout = 10_000 }
    private val input = BufferedInputStream(socket.getInputStream())

    /** Sends [text] as UTF-8. */
    fun write(text: String) = write(text.toByteArray())

    /** Sends [bytes] as they are. */
    fun write(bytes: ByteArray) = socket.getOutputStream().write(bytes)

    /** Sends [content] in chunks, as clients do that don't know the length in advance. */
    fun writeChunks(content: ByteArray) {
        for (start in content.indices step CHUNK_SIZE) {
            val chunk = content.copyOfRange(start, minOf(start + CHUNK_SIZE, content.size))
            write("${chunk.size.toString(16)}\r\n".toByteArray() + chunk + "\r\n".toByteArray())
        }
        write("0\r\n\r\n")
    }

    /**
     * Reads the answer to a request with this [method]. Which answers have a body depends on the method and the status:
     * those to HEAD, and those with 1xx, 204 and 304, have none, whatever their headers say.
     */
    fun read(method: String): Answer {
        val status = readLine().split(' ')[1].toInt()
        val headers = generateSequence { readLine().ifEmpty { null } }
            .map { it.substringBefore(':') to it.substringAfter(':').trim() }.toList()
        val answer = Answer(status, headers, ByteArray(0))
        val length = answer["Content-Length"]
        val body = when {
            method == "HEAD" || status < 200 || status == 204 || status == 304 -> return answer
            answer["Transfer-Encoding"] == "chunked" -> readChunks()
            length != null -> input.readNBytes(length.toInt()).also { assertEquals(length.toInt(), it.size) }
            else -> input.readAllBytes()
        }
        return Answer(status, headers, body)
    }

    /** A line without its end. The test fails if the connection was closed before the line was complete. */
    private fun readLine(): String {
        val bytes = generateSequence { input.read().takeIf { it >= 0 && it != '\n'.code }?.toByte() }.toList()
        return bytes.toByteArray().decodeToString().also { check(it.endsWith('\r')) { "The server hung up" } }.trimEnd()
    }

    /** A body that comes in chunks, up to the empty one that ends it. */
    private fun readChunks(): ByteArray {
        val chunks = generateSequence {
            input.readNBytes(readLine().toInt(16)).also { readLine() }.takeIf { it.isNotEmpty() }
        }
        return chunks.fold(ByteArray(0)) { all, chunk -> all + chunk }
    }

    override fun close() = socket.close()

    private companion object {
        /** Small, so that a character can be divided between two chunks. */
        const val CHUNK_SIZE = 7
    }
}

/**
 * Runs a [test] with a server over an empty directory, for a client that sends these [headers] every time.
 *
 * The server is a real one on a free port of this computer. Without [authentication] nobody has to log in, which leaves
 * the requests as short as possible. How a client logs in has its own test, for the clients that do something special
 * there.
 */
fun clientTest(
    vararg headers: String,
    authentication: Authentication? = null,
    test: ClientTestScope.() -> Unit,
) = withTestDirectory { directory ->
    val store = testStore(directory)
    val server = embeddedServer(Netty, port = 0, host = "127.0.0.1") {
        routing { if (authentication == null) webDav(store) else webDav(store, authentication) }
    }.start()
    try {
        val port = runBlocking { server.engine.resolvedConnectors().single().port }
        ClientTestScope(port, directory, headers.asList()).use(test)
    } finally {
        server.stop(gracePeriodMillis = 0, timeoutMillis = 0)
    }
}
