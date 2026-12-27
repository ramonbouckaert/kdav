package io.bouckaert.kdav.server

import io.ktor.server.netty.NettyApplicationEngine
import io.netty.channel.ChannelHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.handler.codec.http.HttpHeaderNames
import io.netty.handler.codec.http.HttpRequest
import io.netty.handler.codec.http.HttpServerUpgradeHandler
import io.netty.handler.codec.http2.CleartextHttp2ServerUpgradeHandler.PriorKnowledgeUpgradeEvent
import io.netty.handler.codec.http2.DefaultHttp2SettingsFrame
import io.netty.handler.codec.http2.DefaultHttp2WindowUpdateFrame
import io.netty.handler.codec.http2.Http2CodecUtil
import io.netty.handler.codec.http2.Http2FrameListener
import io.netty.handler.codec.http2.Http2FrameListenerDecorator
import io.netty.handler.codec.http2.Http2Headers
import io.netty.handler.codec.http2.Http2MultiplexCodec
import io.netty.handler.codec.http2.Http2Settings
import io.netty.handler.timeout.WriteTimeoutException
import io.netty.handler.timeout.WriteTimeoutHandler
import java.io.IOException

/**
 * Accepts HTTP/2 without TLS (h2c) on the same port as HTTP/1.1, from clients that start with it (RFC 9113 section
 * 3.3). Needs [http1BodiesOnDemand] and [http2Bodies] too.
 */
internal fun NettyApplicationEngine.Configuration.cleartextHttp2() {
    enableH2c = true
    channelPipelineConfig = {
        val upgrade = context(HttpServerUpgradeHandler::class.java).name()
        addBefore(upgrade, null, NoUpgrade)
        addBefore(upgrade, null, Http1Bodies())
        addBefore(upgrade, null, Http1Requests())
        addLast(Http2Start(responseWriteTimeoutSeconds, maxHeaderSize))
    }
}

/**
 * Lets clients that offer to change from HTTP/1.1 to HTTP/2 stay with HTTP/1.1, as RFC 9113 section 3.1 has made that
 * way obsolete. Netty would refuse all such requests that have a body, and Java's client offers it with every request.
 */
@ChannelHandler.Sharable
private object NoUpgrade : ChannelInboundHandlerAdapter() {
    override fun channelRead(context: ChannelHandlerContext, message: Any) {
        if (message is HttpRequest) message.headers().remove(HttpHeaderNames.UPGRADE)
        context.fireChannelRead(message)
    }
}

/** Completes what Ktor sets up when a client starts with HTTP/2. */
private class Http2Start(private val writeTimeout: Int, private val maxHeaders: Int) : ChannelInboundHandlerAdapter() {
    override fun userEventTriggered(context: ChannelHandlerContext, event: Any) {
        if (event is PriorKnowledgeUpgradeEvent) {
            val pipeline = context.pipeline()
            @Suppress("DEPRECATION") // Ktor uses it.
            val decoder = pipeline.get(Http2MultiplexCodec::class.java).decoder()
            decoder.frameListener(HostFromAuthority(decoder.frameListener()))
            // Ktor does these only for HTTP/1.1.
            pipeline.addFirst(WriteTimeoutHandler(writeTimeout))
            pipeline.write(DefaultHttp2SettingsFrame(Http2Settings().maxHeaderListSize(maxHeaders.toLong())))
            // Otherwise one upload that has to wait would stop all others on the connection.
            pipeline.writeAndFlush(DefaultHttp2WindowUpdateFrame(MORE_WINDOW))
        }
        context.fireUserEventTriggered(event)
    }

    /** Lost connections are nothing to warn about in the log. For HTTP/1.1, Ktor sees to that itself. */
    override fun exceptionCaught(context: ChannelHandlerContext, cause: Throwable) {
        if (cause is IOException || cause is WriteTimeoutException) context.close()
        else context.fireExceptionCaught(cause)
    }

    private companion object {
        /** Enough for as many requests at once as Netty allows. */
        val MORE_WINDOW = Http2CodecUtil.SMALLEST_MAX_CONCURRENT_STREAMS * Http2CodecUtil.DEFAULT_WINDOW_SIZE
    }
}

/**
 * Puts the host in the header where HTTP/1.1 has it. HTTP/2 has `:authority` instead, which counts more than a Host
 * header (RFC 9113 section 8.3.1). Ktor does not tell whether that had a port.
 */
private class HostFromAuthority(listener: Http2FrameListener) : Http2FrameListenerDecorator(listener) {
    override fun onHeadersRead(
        context: ChannelHandlerContext, stream: Int, headers: Http2Headers, padding: Int, isEnd: Boolean,
    ) = super.onHeadersRead(context, stream, headers.withHost(), padding, isEnd)

    override fun onHeadersRead(
        context: ChannelHandlerContext, stream: Int, headers: Http2Headers, dependency: Int, weight: Short,
        exclusive: Boolean, padding: Int, isEnd: Boolean,
    ) = super.onHeadersRead(
        context, stream, headers.withHost(), dependency, weight, exclusive, padding, isEnd,
    )

    private fun Http2Headers.withHost() = apply { authority()?.let { set(HttpHeaderNames.HOST, it) } }
}
