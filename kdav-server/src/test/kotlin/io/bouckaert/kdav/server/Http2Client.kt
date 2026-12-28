package io.bouckaert.kdav.server

import io.netty.buffer.ByteBufUtil
import io.netty.buffer.Unpooled
import io.netty.handler.codec.http2.DefaultHttp2Headers
import io.netty.handler.codec.http2.DefaultHttp2HeadersDecoder
import io.netty.handler.codec.http2.DefaultHttp2HeadersEncoder
import io.netty.handler.codec.http2.Http2FrameTypes
import java.io.DataInputStream
import java.net.Socket
import java.nio.ByteBuffer

/** A connection that starts with HTTP/2, on which tests decide about each frame (RFC 9113 section 4.1). */
internal class Http2Client(port: Int) : AutoCloseable {
    /** The [status] is that of an answer, if this has its headers. */
    class Frame(val type: Byte, val flags: Int, val stream: Int, val content: ByteArray, val status: Int?) {
        val isLast: Boolean
            get() = (type == Http2FrameTypes.DATA || type == Http2FrameTypes.HEADERS) && flags and END_STREAM != 0
        val number: Int
            get() = ByteBuffer.wrap(content).getInt()
    }

    class Response(val status: Int, val body: String)

    private val socket = Socket("127.0.0.1", port).apply { soTimeout = 10_000 }
    private val input = DataInputStream(socket.getInputStream().buffered())
    private val encoder = DefaultHttp2HeadersEncoder()
    private val decoder = DefaultHttp2HeadersDecoder(true, 64 * 1024)
    private val unread = mutableListOf<Frame>()

    init {
        socket.getOutputStream().write("PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n".toByteArray())
        write(Http2FrameTypes.SETTINGS, stream = 0)
    }

    private fun write(type: Byte, stream: Int, content: ByteArray = ByteArray(0), flags: Int = 0) {
        val frame = ByteBuffer.allocate(9 + content.size).putInt(content.size shl 8 or type.toInt())
            .put(flags.toByte()).putInt(stream).put(content)
        socket.getOutputStream().write(frame.array())
    }

    /** Sends a request, or the headers that follow a body if there is no [method]. */
    fun headers(
        stream: Int, method: String?, path: String?, vararg headers: Pair<String, String>,
        authority: String? = "localhost", isLast: Boolean = false,
    ) {
        val all = DefaultHttp2Headers()
        if (method != null) all.method(method).path(path).scheme("http")
        if (method != null && authority != null) all.authority(authority)
        for ((name, value) in headers) all.add(name, value)
        val buffer = Unpooled.buffer()
        encoder.encodeHeaders(stream, all, buffer)
        val flags = END_HEADERS or if (isLast) END_STREAM else 0
        write(Http2FrameTypes.HEADERS, stream, ByteBufUtil.getBytes(buffer), flags)
    }

    /** Confirms both settings that the server sends. What they allow counts from then on. */
    fun acknowledgeSettings() = repeat(2) {
        while (read(0).type != Http2FrameTypes.SETTINGS) continue
        write(Http2FrameTypes.SETTINGS, stream = 0, flags = ACK)
    }

    fun data(stream: Int, content: ByteArray, isLast: Boolean = false) =
        write(Http2FrameTypes.DATA, stream, content, if (isLast) END_STREAM else 0)

    /** Lets the server send [count] bytes more on the whole connection (RFC 9113 section 6.9). */
    fun allowMore(count: Int) =
        write(Http2FrameTypes.WINDOW_UPDATE, stream = 0, ByteBuffer.allocate(4).putInt(count).array())

    fun reset(stream: Int, error: Int) =
        write(Http2FrameTypes.RST_STREAM, stream, ByteBuffer.allocate(4).putInt(error).array())

    private fun read(): Frame {
        val head = input.readInt()
        val flags = input.readUnsignedByte()
        val stream = input.readInt()
        val content = input.readNBytes(head ushr 8)
        val type = head.toByte()
        // All headers have to be decoded in the order in which they come.
        val status = if (type != Http2FrameTypes.HEADERS) null
        else decoder.decodeHeaders(stream, Unpooled.wrappedBuffer(content)).status()?.toString()?.toInt()
        return Frame(type, flags, stream, content, status)
    }

    /** The next frame that is about this [stream]. */
    fun read(stream: Int): Frame {
        val index = unread.indexOfFirst { it.stream == stream }
        if (index >= 0) return unread.removeAt(index)
        while (true) {
            val frame = read()
            if (frame.stream == stream) return frame
            unread += frame
        }
    }

    /** Reads a whole answer. */
    fun response(stream: Int): Response {
        val frames = mutableListOf<Frame>()
        do frames += read(stream) while (!frames.last().isLast)
        val body = frames.filter { it.type == Http2FrameTypes.DATA }.joinToString("") { it.content.decodeToString() }
        return Response(frames.firstNotNullOf { it.status }, body)
    }

    override fun close() = socket.close()

    private companion object {
        const val ACK = 1
        const val END_STREAM = 1
        const val END_HEADERS = 4
    }
}
