package io.bouckaert.kdav.protocol.ordering

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.url.Target
import io.bouckaert.kdav.storage.Position
import io.ktor.http.URLDecodeException
import io.ktor.http.decodeURLPart

private const val POSITION = "Position"
private val whitespace = Regex("[ \t]+")

/** Where the request asks for a member to be put in the [collection], if it does (RFC 3648 section 6.1). */
internal suspend fun Exchange.position(collection: Target): Position? {
    val value = call.request.headers[POSITION] ?: return null
    rights.require(collection, Privilege.Bind)
    return parsePosition(value)
}

private fun parsePosition(value: String): Position {
    val words = value.trim().split(whitespace)
    return when (words.first().lowercase() to words.size) {
        "first" to 1 -> Position.First
        "last" to 1 -> Position.Last
        "before" to 2 -> Position.Before(decodeSegment(words[1]))
        "after" to 2 -> Position.After(decodeSegment(words[1]))
        else -> badRequest()
    }
}

/** The name of the member that a [segment] of a URL stands for. */
internal fun decodeSegment(segment: String): String = try {
    segment.decodeURLPart()
} catch (_: URLDecodeException) {
    badRequest()
}
