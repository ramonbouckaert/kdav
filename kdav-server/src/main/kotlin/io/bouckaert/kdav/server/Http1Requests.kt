package io.bouckaert.kdav.server

import io.netty.channel.ChannelDuplexHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelPromise
import io.netty.channel.socket.DuplexChannel
import io.netty.handler.codec.http.DefaultFullHttpResponse
import io.netty.handler.codec.http.HttpContent
import io.netty.handler.codec.http.HttpHeaderNames
import io.netty.handler.codec.http.HttpHeaderValues
import io.netty.handler.codec.http.HttpRequest
import io.netty.handler.codec.http.HttpResponse
import io.netty.handler.codec.http.HttpResponseStatus
import io.netty.handler.codec.http.HttpUtil
import io.netty.handler.codec.http.HttpVersion
import io.netty.handler.codec.http.LastHttpContent
import io.netty.handler.codec.http.TooLongHttpHeaderException
import io.netty.handler.codec.http.TooLongHttpLineException
import io.netty.util.ReferenceCountUtil
import java.util.concurrent.TimeUnit

/**
 * Does for a connection with HTTP/1.1 what Ktor leaves out. By itself, that
 * - works on several requests at once if a client does not wait for the answers, although one can depend on what
 *   another changes (RFC 9112 section 9.3.2),
 * - still does what comes after a request that said it would be the last (section 9.6), and
 * - asks for every body at once, even if it is about to refuse the request (RFC 9110 section 10.1.1).
 *
 * This has to be between Netty's codec and Ktor.
 */
internal class Http1Requests : ChannelDuplexHandler() {
    private lateinit var context: ChannelHandlerContext

    /** The request that Ktor has now, until its answer is sent. */
    @Volatile
    private var current: Request? = null

    /** What has arrived after that. While there is anything, no more is read, so this cannot become large. */
    private val waiting = ArrayDeque<Any>()
    private var isReadLater = false
    private var isClosing = false

    override fun handlerAdded(context: ChannelHandlerContext) {
        this.context = context
    }

    /**
     * What has to be called before waiting for the body of the current request. If the client wants to know first
     * whether to send that, this tells it to. Null if it does not want to know.
     */
    fun bodyRequest(): (() -> Unit)? {
        val request = current?.takeIf { it.isBodyWithheld } ?: return null
        return { if (request.isBodyWithheld) context.executor().execute { askForBody(request) } }
    }

    private fun askForBody(request: Request) {
        if (!request.isBodyWithheld) return
        request.isBodyWithheld = false
        context.writeAndFlush(DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.CONTINUE))
    }

    override fun channelRead(context: ChannelHandlerContext, message: Any) {
        when {
            isClosing -> ReferenceCountUtil.release(message)
            waiting.isNotEmpty() || hasToWait(message) -> waiting += message
            else -> passOn(message)
        }
    }

    private fun hasToWait(message: Any) = message is HttpRequest && current != null

    private fun passOn(message: Any) {
        if (message is HttpContent) current?.isBodyWithheld = false
        if (message is HttpRequest) current = Request(message)
        context.fireChannelRead(message)
    }

    override fun channelReadComplete(context: ChannelHandlerContext) {
        context.fireChannelReadComplete()
        if (isClosing) context.read()
    }

    override fun read(context: ChannelHandlerContext) {
        if (waiting.isEmpty()) context.read() else isReadLater = true
    }

    override fun write(context: ChannelHandlerContext, message: Any, promise: ChannelPromise) {
        val request = current
        if (message is HttpResponse) request?.prepare(message)
        context.write(message, promise)
        if (request != null && message is LastHttpContent) promise.addListener { onAnswered(request) }
    }

    private fun onAnswered(request: Request) {
        current = null
        when {
            !context.channel().isActive -> return
            request.isLast -> closeInStages()
            waiting.isNotEmpty() -> passOnNext()
        }
    }

    private fun passOnNext() {
        do passOn(waiting.removeFirst()) while (waiting.isNotEmpty() && !hasToWait(waiting.first()))
        context.fireChannelReadComplete() // Ktor sends nothing before that.
        if (waiting.isEmpty() && isReadLater) {
            isReadLater = false
            context.read()
        }
    }

    /**
     * Closes the connection only when the client has done so too. If it is still sending, it would otherwise lose the
     * answer (RFC 9112 section 9.6).
     */
    private fun closeInStages() {
        isClosing = true
        forgetWaiting()
        (context.channel() as DuplexChannel).shutdownOutput()
        context.executor().schedule({ context.close() }, CLOSE_TIMEOUT, TimeUnit.SECONDS)
        context.read()
    }

    /** Ktor closes the connection as soon as the last answer is sent. */
    override fun close(context: ChannelHandlerContext, promise: ChannelPromise) {
        if (isClosing) context.channel().closeFuture().addListener { promise.setSuccess() }
        else context.close(promise)
    }

    override fun channelInactive(context: ChannelHandlerContext) {
        forgetWaiting()
        context.fireChannelInactive()
    }

    private fun forgetWaiting() {
        waiting.forEach(ReferenceCountUtil::release)
        waiting.clear()
    }

    private class Request(request: HttpRequest) {
        /** What is wrong with the request, if Ktor would only say that it is bad. */
        private val problem = when (request.decoderResult().cause()) {
            is TooLongHttpLineException -> HttpResponseStatus.REQUEST_URI_TOO_LONG
            is TooLongHttpHeaderException -> HttpResponseStatus.REQUEST_HEADER_FIELDS_TOO_LARGE
            else -> null
        }

        /** Whether the client waits with the body until it is asked for it. */
        @Volatile
        var isBodyWithheld = HttpUtil.is100ContinueExpected(request)

        /** Whether nothing that follows on this connection counts. */
        var isLast = request.decoderResult().isFailure || !HttpUtil.isKeepAlive(request)
            private set

        init {
            if (isBodyWithheld) request.headers().remove(HttpHeaderNames.EXPECT) // or Ktor would ask for it at once
        }

        /** Completes the first part of the answer. */
        fun prepare(answer: HttpResponse) {
            if (problem != null) answer.status = problem
            // Nobody can tell whether a client that was never asked for the body still sends it.
            if (isBodyWithheld) isLast = true
            isBodyWithheld = false
            if (isLast) answer.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE)
        }
    }

    private companion object {
        /** How many seconds a client has to close the connection after the last answer. */
        const val CLOSE_TIMEOUT = 5L
    }
}
