package io.bouckaert.kdav.server

import io.ktor.http.HttpHeaders
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.netty.NettyApplicationCall
import io.netty.channel.ChannelDuplexHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelPromise
import io.netty.handler.codec.http2.DefaultHttp2DataFrame
import io.netty.handler.codec.http2.DefaultHttp2Headers
import io.netty.handler.codec.http2.DefaultHttp2HeadersFrame
import io.netty.handler.codec.http2.DefaultHttp2ResetFrame
import io.netty.handler.codec.http2.Http2DataFrame
import io.netty.handler.codec.http2.Http2Error
import io.netty.handler.codec.http2.Http2HeadersFrame
import io.netty.handler.codec.http2.Http2ResetFrame
import io.netty.handler.codec.http2.Http2Stream
import io.netty.handler.codec.http2.Http2StreamChannel

/** Receives the bodies of requests over HTTP/2 the way that Ktor and [http1BodiesOnDemand] do it for HTTP/1.1. */
internal val http2Bodies = createApplicationPlugin("Http2Bodies") {
    onCall { call ->
        val context = (call as? NettyApplicationCall ?: return@onCall).context
        val channel = context.channel() as? Http2StreamChannel ?: return@onCall
        val isExpectant = call.request.headers[HttpHeaders.Expect].equals("100-continue", ignoreCase = true)
        val body = Http2Body(channel, isExpectant)
        if (isExpectant) call.beforeBody { context.executor().execute(body::askForIt) }
        context.executor().execute {
            // Otherwise everything has arrived already.
            if (channel.stream().state() == Http2Stream.State.OPEN) {
                channel.pipeline().addBefore(context.name(), null, body)
            }
        }
    }
}

/**
 * A body that has not arrived completely. This is between Netty and Ktor, which by itself
 * - keeps in memory whatever comes faster than it is stored, even if nobody will read it,
 * - waits forever for the rest if the connection is lost,
 * - takes headers after the body for another request, and
 * - does not tell clients to send it if they wait for that (RFC 9110 section 10.1.1), as they do if this [isExpectant].
 */
private class Http2Body(private val channel: Http2StreamChannel, private val isExpectant: Boolean) :
    ChannelDuplexHandler() {
    private var isWithheld = false
    private var hasEnded = false

    override fun handlerAdded(context: ChannelHandlerContext) {
        isWithheld = isExpectant
        channel.config().isAutoRead = false
        context.read()
    }

    fun askForIt() {
        if (!isWithheld) return
        isWithheld = false
        channel.writeAndFlush(DefaultHttp2HeadersFrame(DefaultHttp2Headers().status("100")))
    }

    override fun channelRead(context: ChannelHandlerContext, message: Any) {
        isWithheld = false
        when (message) {
            is Http2DataFrame -> {
                hasEnded = message.isEndStream
                context.fireChannelRead(PacedData(message, context))
            }
            is Http2HeadersFrame -> {
                hasEnded = true
                context.fireChannelRead(DefaultHttp2DataFrame(true))
            }
            // To Ktor, a reset without an error is the end of the body.
            is Http2ResetFrame -> cutOff(context)
            else -> context.fireChannelRead(message)
        }
    }

    override fun channelInactive(context: ChannelHandlerContext) {
        cutOff(context)
        context.fireChannelInactive()
    }

    private fun cutOff(context: ChannelHandlerContext) {
        if (hasEnded) return
        hasEnded = true
        context.fireChannelRead(DefaultHttp2ResetFrame(Http2Error.CANCEL))
    }

    /** Tells a client that is still sending after the whole answer to stop (RFC 9113 section 8.1). */
    override fun write(context: ChannelHandlerContext, message: Any, promise: ChannelPromise) {
        isWithheld = false
        val isLast = message is Http2HeadersFrame && message.isEndStream ||
            message is Http2DataFrame && message.isEndStream
        if (isLast) {
            promise.addListener {
                if (channel.stream().state() == Http2Stream.State.HALF_CLOSED_LOCAL) {
                    context.writeAndFlush(DefaultHttp2ResetFrame(Http2Error.NO_ERROR))
                }
            }
        }
        context.write(message, promise)
    }

    /** Asks for more when Ktor is done with this. Until then, the client can send only what fits in its window. */
    private class PacedData(private val data: Http2DataFrame, private val context: ChannelHandlerContext) :
        Http2DataFrame by data {
        override fun release(): Boolean = data.release().also { context.read() }

        // Netty passes on what these return.
        override fun touch(): Http2DataFrame = apply { data.touch() }

        override fun touch(hint: Any?): Http2DataFrame = apply { data.touch(hint) }
    }
}
