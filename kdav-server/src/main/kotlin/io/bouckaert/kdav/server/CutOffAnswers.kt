package io.bouckaert.kdav.server

import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.hooks.ResponseBodyReadyForSend
import io.ktor.server.netty.NettyApplicationCall
import io.ktor.server.netty.suspendAwait
import io.ktor.server.routing.RoutingPipelineCall
import io.ktor.utils.io.ByteWriteChannel
import io.netty.channel.ChannelHandlerContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Makes sure that clients notice if an answer fails after its start has been sent. If Ktor is just sending a part of it
 * then, it takes the failure for the end. So a list would look complete, and the client would wait for the rest of a
 * file.
 */
internal val cutOffAnswers = createApplicationPlugin("CutOffAnswers") {
    on(ResponseBodyReadyForSend) { call, content ->
        val engineCall = (call as? RoutingPipelineCall)?.engineCall
        if (engineCall is NettyApplicationCall && content is OutgoingContent.WriteChannelContent) {
            transformBodyTo(WholeOrCutOff(content, engineCall.context))
        }
    }
}

/** This [content], but the connection is closed if writing it fails. With HTTP/2, that is only the stream. */
private class WholeOrCutOff(
    private val content: OutgoingContent.WriteChannelContent,
    private val context: ChannelHandlerContext,
) : OutgoingContent.WriteChannelContent() {
    override val contentType: ContentType? get() = content.contentType
    override val contentLength: Long? get() = content.contentLength
    override val status: HttpStatusCode? get() = content.status
    override val headers: Headers get() = content.headers

    override suspend fun writeTo(channel: ByteWriteChannel) = try {
        content.writeTo(channel)
    } catch (e: Throwable) {
        // Ktor must not know before this is done, or it could still send the end.
        withContext(NonCancellable) { context.close().suspendAwait() }
        throw e
    }
}
