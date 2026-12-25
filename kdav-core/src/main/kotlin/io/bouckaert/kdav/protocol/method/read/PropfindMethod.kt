package io.bouckaert.kdav.protocol.method.read

import io.bouckaert.kdav.protocol.answer.answer
import io.bouckaert.kdav.protocol.answer.answerStyle
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.exchange.contentLocation
import io.bouckaert.kdav.protocol.http.DEPTH_NOROOT
import io.bouckaert.kdav.protocol.http.MINIMAL
import io.bouckaert.kdav.protocol.http.PREFER
import io.bouckaert.kdav.protocol.http.PROPFIND
import io.bouckaert.kdav.protocol.http.depth
import io.bouckaert.kdav.protocol.http.preferences
import io.bouckaert.kdav.protocol.http.preferencesApplied
import io.bouckaert.kdav.protocol.http.receiveXml
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.property.parsePropfind
import io.bouckaert.kdav.protocol.property.properties
import io.bouckaert.kdav.protocol.response.respondMultiStatus
import io.ktor.http.HttpHeaders
import io.ktor.server.response.header

/** Reports the properties of a resource, and of what is in it. */
internal object PropfindMethod : DavMethod {
    override val name = PROPFIND

    override suspend fun Exchange.answer() {
        // For caches, whether or not there are any preferences (RFC 7240 section 2).
        call.response.header(HttpHeaders.Vary, PREFER)
        val depth = call.depth(default = Int.MAX_VALUE)
        val resource = findReadable()
        val request = parsePropfind(call.receiveXml())
        // Listed before the response starts, so that a failure can still set the status.
        val members = if (resource.isCollection && depth > 0) resources.members(resource) else emptyList()
        contentLocation(resource.isCollection)

        val style = answerStyle()
        val excludesRoot = depth > 0 && call.preferences.excludesRoot
        call.preferencesApplied(MINIMAL.takeIf { style.omitsMissing }, DEPTH_NOROOT.takeIf { excludesRoot })
        call.respondMultiStatus {
            fun write(found: Described) =
                answer(found, style) { properties(request, found, omitMissing = style.omitsMissing) }
            if (!excludesRoot) write(resource)
            resources.walk(members, recurse = depth > 1) { write(it) }
        }
    }
}
