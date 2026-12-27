package io.bouckaert.kdav.protocol.http

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.httpMethod
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes

/** Answers a HEAD request, for which GET would send this [length] and [type]. */
internal suspend fun ApplicationCall.respondHead(status: HttpStatusCode, type: ContentType, length: Long?) =
    respond(object : OutgoingContent.NoContent() {
        override val status = status
        override val contentLength = length
        override val contentType = type
    })

/**
 * Runs [answer], which sends a response of this [type] in parts, or answers a HEAD request with only its headers.
 * [caching] is the `Cache-Control` for it, which is also sent if [check] fails, because a 304 needs it too (RFC 9110
 * section 15.4.5).
 */
internal suspend fun ApplicationCall.respondInParts(
    type: ContentType,
    caching: String,
    check: () -> Unit = {},
    answer: suspend () -> Unit,
) {
    response.header(HttpHeaders.CacheControl, caching)
    check()
    response.header("X-Accel-Buffering", "no") // or nginx would keep the start until there is more
    if (request.httpMethod == HttpMethod.Head) respondHead(HttpStatusCode.OK, type, length = null) else answer()
}

/** Answers a GET request with this [content], or a HEAD request with only what describes it. */
internal suspend fun ApplicationCall.respondDocument(content: ByteArray, type: ContentType) =
    if (request.httpMethod == HttpMethod.Head) respondHead(HttpStatusCode.OK, type, content.size.toLong())
    else respondBytes(content, type)
