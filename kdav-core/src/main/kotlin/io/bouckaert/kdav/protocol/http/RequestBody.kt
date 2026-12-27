package io.bouckaert.kdav.protocol.http

import io.bouckaert.kdav.protocol.failure.DavException
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.contentLength
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.utils.io.exhausted

/**
 * Fails if the request has a body that kdav would not understand. If the method [takesBody], that is one which is
 * compressed: stored as it is, nobody could tell any more that it is not the file itself. For the other methods, it is
 * any body at all, because the client means something by it (RFC 4918 section 8.4).
 */
internal suspend fun ApplicationCall.checkBody(takesBody: Boolean) {
    // The server has undone only this one (RFC 9112 section 6.1).
    if (codings(HttpHeaders.TransferEncoding).any { it != "chunked" }) throw DavException(HttpStatusCode.NotImplemented)
    val isEncoded = codings(HttpHeaders.ContentEncoding).any { it != NOT_ENCODED }
    if (takesBody && !isEncoded || !hasBody()) return
    if (takesBody) response.header(HttpHeaders.AcceptEncoding, NOT_ENCODED) // RFC 9110 section 12.5.3
    throw DavException(HttpStatusCode.UnsupportedMediaType)
}

private const val NOT_ENCODED = "identity"

private fun ApplicationCall.codings(header: String): List<String> =
    request.headers.getAll(header).orEmpty().flatMap { it.split(',') }.map { it.trim().lowercase() }
        .filter { it.isNotEmpty() }

/** Whether there is anything in the body. If the client does not say, this waits for the start of it. */
private suspend fun ApplicationCall.hasBody(): Boolean =
    request.contentLength()?.let { it > 0 } ?: !request.receiveChannel().exhausted()
