package io.bouckaert.kdav.fuse

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Stands between a client and the server that listens on [port], and remembers all that they send. If this [hides]
 * compression, neither of them hears that the other one can do it, as if that were an old one.
 */
internal class Wire(private val port: Int, private val hides: Boolean = false) : AutoCloseable {
    /** A request and the answer to it, as they were sent. */
    class Exchange(val request: Message, val answer: Message)

    /** The first line and the headers are in [head], and the [body] may be compressed. */
    class Message(private val head: String, val body: ByteArray) {
        val start = head.lines().first()

        /** The names of all headers, in small letters. */
        val names get() = head.trim().lines().drop(1).map { it.substringBefore(':').lowercase() }

        operator fun get(name: String): String? = head.lines().drop(1)
            .find { it.substringBefore(':').equals(name, ignoreCase = true) }?.substringAfter(": ")
    }

    private class Connection(val client: Socket, val server: Socket) {
        val requests = ByteArrayOutputStream()
        val answers = ByteArrayOutputStream()
    }

    private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val connections = CopyOnWriteArrayList<Connection>()
    val url = URI("http://127.0.0.1:${socket.localPort}")

    init {
        background {
            while (true) {
                val client = socket.accept()
                val connection = Connection(client, Socket(InetAddress.getLoopbackAddress(), port))
                connections += connection
                // Otherwise, the end of an answer would wait until the client has confirmed that it has the start.
                for (side in listOf(client, connection.server)) side.tcpNoDelay = true
                background { pass(client.getInputStream(), connection.server, connection.requests) }
                background { pass(connection.server.getInputStream(), client, connection.answers) }
            }
        }
    }

    private fun background(action: () -> Unit) = thread(isDaemon = true) {
        try {
            action()
        } catch (_: IOException) {
            // One side has closed the connection.
        }
    }

    private fun pass(from: InputStream, to: Socket, log: OutputStream): Unit = to.use {
        val bytes = ByteArray(64 shl 10)
        while (true) {
            val count = from.read(bytes)
            if (count < 0) return
            val sent = if (hides) hide(bytes.copyOf(count)) else bytes.copyOf(count)
            synchronized(log) { log.write(sent) }
            to.getOutputStream().write(sent)
        }
    }

    /** Gives the headers about compression other names, which are as long. */
    private fun hide(bytes: ByteArray): ByteArray = bytes.toString(Charsets.ISO_8859_1)
        .replace("Accept-Encoding: zstd", "Xccept-Encoding: zstd").replace(", kdav-", ", xdav-")
        .toByteArray(Charsets.ISO_8859_1)

    /** All that has been asked and answered so far. What is still on its way does not count. */
    fun exchanges(): List<Exchange> = connections.flatMap { connection ->
        val requests = read(connection.requests) { true }
        val answers = read(connection.answers) { index -> !requests[index].start.startsWith("HEAD ") }
        requests.zip(answers, ::Exchange)
    }

    private fun read(log: ByteArrayOutputStream, hasBody: (index: Int) -> Boolean): List<Message> {
        val input = ByteArrayInputStream(synchronized(log) { log.toByteArray() })
        val messages = mutableListOf<Message>()
        try {
            while (true) messages += readMessage(input) { hasBody(messages.size) }
        } catch (_: EOFException) {
            return messages
        }
    }

    private fun readMessage(input: InputStream, hasBody: () -> Boolean): Message {
        val head = readUntil(input, "\r\n\r\n")
        val message = Message(head, ByteArray(0))
        val body = when {
            !hasBody() -> ByteArray(0)
            message["Transfer-Encoding"] == "chunked" -> readChunks(input)
            else -> readBytes(input, message["Content-Length"]?.toInt() ?: 0)
        }
        return Message(head, body)
    }

    private fun readChunks(input: InputStream): ByteArray {
        val body = ByteArrayOutputStream()
        do {
            val chunk = readBytes(input, readUntil(input, "\r\n").trim().toInt(16))
            body.write(chunk)
            readUntil(input, "\r\n")
        } while (chunk.isNotEmpty())
        return body.toByteArray()
    }

    private fun readUntil(input: InputStream, end: String): String {
        val text = StringBuilder()
        while (!text.endsWith(end)) text.append(readBytes(input, 1).single().toInt().toChar())
        return text.toString()
    }

    private fun readBytes(input: InputStream, count: Int): ByteArray =
        input.readNBytes(count).also { if (it.size < count) throw EOFException() }

    override fun close() {
        socket.close()
        connections.forEach {
            it.client.close()
            it.server.close()
        }
    }
}
