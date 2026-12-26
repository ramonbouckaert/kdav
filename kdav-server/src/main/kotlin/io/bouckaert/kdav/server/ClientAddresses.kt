package io.bouckaert.kdav.server

import io.ktor.http.HttpHeaders
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.plugins.mutableOriginConnectionPoint

private val address = Regex("""[\da-fA-F.:\[\]]+""")

/**
 * Finds out from a proxy who has sent a request. Only the last address is from the proxy. Those before it are what the
 * client itself has sent, which can be anything.
 */
internal val clientAddresses = createApplicationPlugin("ClientAddresses") {
    onCall { call ->
        val last = call.request.headers.getAll(HttpHeaders.XForwardedFor)?.last()?.substringAfterLast(',')?.trim()
        if (last != null && address.matches(last)) call.mutableOriginConnectionPoint.remoteAddress = last
    }
}
