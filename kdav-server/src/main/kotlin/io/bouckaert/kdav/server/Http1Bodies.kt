package io.bouckaert.kdav.server

import io.netty.buffer.ByteBuf
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.handler.codec.PrematureChannelClosureException
import io.netty.handler.codec.http.DefaultHttpContent
import io.netty.handler.codec.http.HttpRequest
import io.netty.handler.codec.http.LastHttpContent

/**
 * Makes reading the body of a request over HTTP/1.1 fail if the connection is lost before its end, or if a chunk is
 * invalid. Ktor by itself ends the body there as if it were complete, and nobody can tell without a `Content-Length`
 * (RFC 9112 section 8). This has to be between Netty's codec and Ktor.
 */
internal class Http1Bodies : ChannelInboundHandlerAdapter() {
    private var isInBody = false

    override fun channelRead(context: ChannelHandlerContext, message: Any) {
        // After an invalid chunk, the codec says that this is the end. Ktor cancels the request then, but that can come
        // too late.
        if (isInBody && message is LastHttpContent && message.decoderResult().isFailure) {
            context.fireChannelRead(CutOff())
        }
        if (message is HttpRequest) isInBody = true
        if (message is LastHttpContent) isInBody = false
        context.fireChannelRead(message)
    }

    override fun channelInactive(context: ChannelHandlerContext) {
        if (isInBody) context.fireChannelRead(CutOff())
        context.fireChannelInactive()
    }

    /**
     * Ktor fails the body with what this throws. An exception from Netty would only cancel the body, which Ktor takes for
     * its end too, unless Java runs with assertions.
     */
    private class CutOff : DefaultHttpContent(Unpooled.EMPTY_BUFFER) {
        override fun content(): ByteBuf = throw PrematureChannelClosureException("The body is not complete")
    }
}
