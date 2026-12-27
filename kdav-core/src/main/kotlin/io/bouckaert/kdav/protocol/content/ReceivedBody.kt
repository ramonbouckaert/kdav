package io.bouckaert.kdav.protocol.content

import io.bouckaert.kdav.protocol.failure.badRequest
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.contentLength
import io.ktor.server.request.receiveChannel
import io.ktor.utils.io.copyTo
import java.nio.channels.WritableByteChannel

/** Writes the body of the request to [sink], and returns its length. That must be what the client said, if it did. */
internal suspend fun ApplicationCall.receiveBody(sink: WritableByteChannel): Long {
    val received = receiveChannel().copyTo(sink)
    val expected = request.contentLength()
    if (expected != null && received != expected) badRequest()
    return received
}
