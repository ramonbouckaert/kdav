package io.bouckaert.kdav.server

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.net.Socket

/** A connection on which tests decide themselves what to send over HTTP/1.1, and when. */
internal class Http1Client(port: Int) : Closeable {
    class Response(val status: Int, private val headers: Map<String, String>, val body: String) {
        operator fun get(name: String): String? = headers[name.lowercase()]
    }

    val socket = Socket("127.0.0.1", port).apply { soTimeout = 10_000 }
    private val input = BufferedInputStream(socket.getInputStream())

    fun send(text: String) = socket.getOutputStream().write(text.toByteArray())

    /** Sends a request with a Host header and these, and with this [body] if there is one. */
    fun request(line: String, vararg headers: String, body: String? = null) {
        val length = if (body == null) emptyList() else listOf("Content-Length: ${body.toByteArray().size}")
        val head = listOf("$line HTTP/1.1", "Host: localhost") + headers + length
        send(head.joinToString("\r\n", postfix = "\r\n\r\n") + body.orEmpty())
    }

    private fun line(): String {
        val line = generateSequence { input.read().takeIf { it >= 0 && it != '\n'.code } }
        return line.map { it.toChar() }.joinToString("").trimEnd()
    }

    /** Reads the next answer. */
    fun response(): Response {
        val status = line().split(' ')[1].toInt()
        val headers = generateSequence { line().ifEmpty { null } }
            .associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        val length = headers["content-length"]?.toInt()
        val body = when {
            status == 100 || status == 204 -> ByteArray(0)
            length != null -> input.readNBytes(length)
            else -> chunks()
        }
        return Response(status, headers, body.decodeToString())
    }

    private fun chunks(): ByteArray {
        val body = ByteArrayOutputStream()
        do {
            val size = line().toInt(16)
            body.write(input.readNBytes(size))
            line()
        } while (size > 0)
        return body.toByteArray()
    }

    /** Whether the server has closed the connection, or does so soon, without sending anything more. */
    fun isAtEnd(): Boolean = input.read() < 0

    override fun close() = socket.close()
}
