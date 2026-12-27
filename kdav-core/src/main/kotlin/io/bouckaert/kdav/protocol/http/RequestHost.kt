package io.bouckaert.kdav.protocol.http

import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.uri.UriReference
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin

private val fullUrl = Regex("^https?://([^/?]*)", RegexOption.IGNORE_CASE)
private val defaultPort = Regex(":(80|443)?$")

/**
 * The host and port that the client used. If there is a whole URL in the request line, that counts and the Host header
 * does not (RFC 9112 section 3.2.2). HTTP/2 has no Host header.
 */
internal val ApplicationCall.host: String
    get() = fullUrl.find(request.local.uri)?.groupValues?.get(1)
        ?: request.headers[HttpHeaders.Host]
        ?: request.origin.run { "$serverHost:$serverPort" }

/**
 * Fails if the Host header makes no sense, or if it is missing from HTTP/1.1 (RFC 9112 section 3.2). HTTP/2 can do
 * without it.
 */
internal fun ApplicationCall.checkHost() {
    val host = request.headers[HttpHeaders.Host]
    val isLegal = if (host == null) request.local.version != "HTTP/1.1" else isLegalHost(host)
    if (!isLegal) badRequest()
}

/** Whether [host] can be a host with or without a port. It cannot have a user name. */
internal fun isLegalHost(host: String): Boolean =
    host.none { it in "/?#@" } && UriReference.parse("//$host") != null

/**
 * Whether a page on another website sent this. Browsers let any page send a POST to any server, although they
 * ask the server first about the other methods that change things.
 */
internal val ApplicationCall.isFromAnotherSite: Boolean
    get() = request.headers[HttpHeaders.Origin]?.let { !isSameServer(it.substringAfter("://"), host) } ?: false

/** HTTP and HTTPS count as the same server, because a proxy in front of kdav may be handling HTTPS. */
internal fun isSameServer(authority: String, host: String): Boolean =
    authority.withoutDefaultPort() == host.withoutDefaultPort()

private fun String.withoutDefaultPort() = substringAfterLast('@').lowercase().replace(defaultPort, "")
