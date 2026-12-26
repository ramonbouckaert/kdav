package io.bouckaert.kdav.server

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.response.respondText

/** `localhost`, a name in it, or an IP address, with or without a port. To browsers, `1.2` is an address. */
private val localName =
    Regex("""(?:(?:[\w-]+\.)*localhost\.?|[\d.]+|\[[\da-f:.]+])(?::\d*)?""", RegexOption.IGNORE_CASE)

/** The server does not answer for the host in the URL (RFC 9110 section 15.5.20). */
private val misdirected = HttpStatusCode(421, "Misdirected Request")

/**
 * Answers only requests for this computer. If nobody has to log in, being able to reach kdav is all that it takes. A
 * website can make its own name lead to this computer, and browsers then let its pages use kdav as if it were a part of
 * that website (DNS rebinding). Nobody can do that with these names.
 */
internal val localNamesOnly = createApplicationPlugin("LocalNamesOnly") {
    onCall { call ->
        val host = serverPart.find(call.request.local.uri)?.value?.substringAfter("://")
            ?: call.request.headers[HttpHeaders.Host]
        // Every browser says which host it wants.
        if (host != null && !localName.matches(host)) {
            call.respondText(
                "Without \"users\", kdav answers only at localhost or an IP address.\n",
                status = misdirected,
            )
        }
    }
}
