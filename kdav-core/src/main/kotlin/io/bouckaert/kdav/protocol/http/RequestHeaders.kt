package io.bouckaert.kdav.protocol.http

import io.bouckaert.kdav.protocol.failure.badRequest
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall

/** Whether the request may replace something. */
internal val ApplicationCall.overwrite: Boolean
    get() = when (request.headers[HttpHeaders.Overwrite]?.uppercase()) {
        null, "T" -> true
        "F" -> false
        else -> badRequest()
    }

/** How far a request reaches that can be limited to a collection and its members. */
internal fun ApplicationCall.depth(default: Int): Int =
    request.headers[HttpHeaders.Depth]?.let(::parseDepth) ?: default

/** How far something reaches that a client describes like in the `Depth` header (RFC 4918 section 10.2). */
internal fun parseDepth(value: String): Int = when (value.lowercase()) {
    "0" -> 0
    "1" -> 1
    "infinity" -> Int.MAX_VALUE
    else -> badRequest()
}

/**
 * Whether the request is for everything in a collection too, as it is if it does not say. That is all or nothing for
 * most methods, so this is null if the client wants anything else.
 */
internal val ApplicationCall.isInfinite: Boolean?
    get() = when (request.headers[HttpHeaders.Depth]?.lowercase()) {
        null, "infinity" -> true
        "0" -> false
        else -> null
    }
