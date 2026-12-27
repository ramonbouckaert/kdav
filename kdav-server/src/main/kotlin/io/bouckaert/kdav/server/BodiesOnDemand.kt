package io.bouckaert.kdav.server

import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.netty.NettyApplicationCall
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI

/**
 * Lets [Http1Requests] ask for the body of a request over HTTP/1.1 only when something reads it. If the request is
 * refused before that, the client does not have to send it.
 */
internal val http1BodiesOnDemand = createApplicationPlugin("Http1BodiesOnDemand") {
    onCall { call ->
        if (call !is NettyApplicationCall) return@onCall
        call.context.pipeline().get(Http1Requests::class.java)?.bodyRequest()?.let { call.beforeBody(it) }
    }
}

/** Has anything that waits for the body of this request call [ask] first, maybe many times. */
@OptIn(InternalAPI::class)
internal fun NettyApplicationCall.beforeBody(ask: () -> Unit) {
    val body = request.receiveChannel()
    request.setReceiveChannel(object : ByteReadChannel by body {
        override suspend fun awaitContent(min: Int): Boolean {
            ask()
            return body.awaitContent(min)
        }
    })
}
