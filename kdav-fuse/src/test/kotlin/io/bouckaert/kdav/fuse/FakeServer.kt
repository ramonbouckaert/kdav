package io.bouckaert.kdav.fuse

import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Answers what no good server would. [answer] gets each request and writes the response. After that, the connection is
 * closed if it returns false.
 */
internal class FakeServer(
    port: Int = 0,
    private val answer: (request: Request, response: OutputStream) -> Boolean,
) : AutoCloseable {
    private val socket = ServerSocket(port, 50, InetAddress.getLoopbackAddress())
    private val connections = CopyOnWriteArrayList<Socket>()

    val requests = CopyOnWriteArrayList<Request>()

    /** How many connections there have been. */
    val connectionCount: Int get() = connections.size
    val url = URI("http://127.0.0.1:${socket.localPort}")

    init {
        thread(isDaemon = true) {
            try {
                while (true) socket.accept().also { connections += it }.let { thread(isDaemon = true) { serve(it) } }
            } catch (_: SocketException) {
                // The test is over.
            }
        }
    }

    private fun serve(connection: Socket): Unit = connection.use {
        try {
            val input = it.getInputStream().buffered()
            do {
                val head = readHead(input) ?: return
                val length = Regex("(?i)content-length: (\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
                val request = Request(head, input.readNBytes(length).decodeToString())
                requests += request
                val goesOn = answer(request, it.getOutputStream())
            } while (goesOn)
        } catch (_: SocketException) {
            // The client has given up.
        }
    }

    private fun readHead(input: InputStream): String? {
        val text = StringBuilder()
        while (!text.endsWith("\r\n\r\n")) {
            val byte = input.read()
            if (byte < 0) return null
            text.append(byte.toChar())
        }
        return text.toString()
    }

    override fun close() {
        socket.close()
        connections.forEach { it.close() }
    }

    companion object {
        /** Always answers this [response], with \n for line breaks in the headers. */
        fun always(response: String) = FakeServer { _, output ->
            output.write(text(response))
            true
        }

        /** Answers each request with what [answer] returns for it, with \n for line breaks in the headers. */
        fun answering(answer: (Request) -> String) = FakeServer { request, output ->
            output.write(text(answer(request)))
            true
        }

        /** Says that everything has worked. What ends with a slash is a folder, and everything else is a small file. */
        fun agreeing() = answering {
            when (it.method) {
                "PROPFIND" -> found(it.target, if (it.target.endsWith('/')) COLLECTION else "")
                "GET" -> "HTTP/1.1 206 Partial Content\nContent-Range: bytes 0-4/5\nETag: \"e\"\n" +
                    "Content-Length: 5\n\nhello"
                else -> empty(204)
            }
        }

        /** An answer without a body, with this [status] and these [headers]. */
        fun empty(status: Int, vararg headers: String) =
            "HTTP/1.1 $status Status\n" + headers.joinToString("") { "$it\n" } + "Content-Length: 0\n\n"

        /** The answer with this [xml]. */
        fun xml(xml: String, type: String = "application/xml") =
            "HTTP/1.1 207 Multi-Status\nContent-Type: $type\nContent-Length: ${xml.toByteArray().size}\n\n$xml"

        /** The answer that has these [responses], one for each resource. */
        fun multiStatus(vararg responses: String) =
            xml("<multistatus xmlns=\"DAV:\">${responses.joinToString("")}</multistatus>")

        /** What a multistatus says about the resource at [href], if it has these [properties]. */
        fun resource(href: String, properties: String = "") = "<response><href>$href</href><propstat>" +
            "<prop>$properties</prop><status>HTTP/1.1 200 OK</status></propstat></response>"

        /** The answer to a PROPFIND of the one resource at [href], which has these [properties]. */
        fun found(href: String, properties: String = "") = multiStatus(resource(href, properties))

        /** The property of a folder. */
        const val COLLECTION = "<resourcetype><collection/></resourcetype>"

        fun text(response: String): ByteArray {
            val (headers, body) = response.split("\n\n", limit = 2)
            return (headers.replace("\n", "\r\n") + "\r\n\r\n" + body).toByteArray()
        }
    }
}
