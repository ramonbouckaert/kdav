package io.bouckaert.kdav.protocol.redirect

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.url.Target
import io.bouckaert.kdav.storage.FoundRedirect
import io.ktor.http.HttpHeaders
import io.ktor.server.request.uri
import io.ktor.server.response.header
import io.ktor.server.response.respond

/**
 * Sends the client to where the redirect that was [found] leads (RFC 4437 sections 5 and 11). The last [below]
 * segments of the request's path come after it.
 */
internal suspend fun Exchange.redirect(found: FoundRedirect, below: Int) {
    val isTarget = found.path == target.path
    val reached = Target(found.path, hasTrailingSlash = !isTarget || target.hasTrailingSlash)
    rights.require(reached, Privilege.ReadProperties)
    val reference = urls.server + urls.href(found.path, isCollection = false)
    val location = found.redirect.location(reference, endOfPath(call.request.uri, below))
    call.response.header(HttpHeaders.Location, location)
    call.response.header(REDIRECT_REF, found.redirect.target)
    call.response.header(HttpHeaders.Vary, APPLY_TO_REDIRECT_REF)
    call.respond(found.redirect.status)
}

/** The last [count] segments of the path of a request's [uri] with the slashes around them, and any query. */
private fun endOfPath(uri: String, count: Int): String {
    val path = uri.substringBefore('?')
    var end = path.trimEnd('/').length
    repeat(count) { end = path.take(end).substringBeforeLast('/').trimEnd('/').length }
    return uri.drop(end)
}
