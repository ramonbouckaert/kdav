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
import io.bouckaert.kdav.protocol.property.PropertyRequest
import io.bouckaert.kdav.protocol.property.parsePropfind
import io.bouckaert.kdav.protocol.property.properties
import io.bouckaert.kdav.protocol.response.respondMultiStatus
import io.bouckaert.kdav.storage.ResourcePath
import io.ktor.http.HttpHeaders
import io.ktor.server.response.header

/** Reports the properties of a resource, and of what is in it, while the store still looks for the rest of that. */
internal object PropfindMethod : DavMethod {
    override val name = PROPFIND

    override suspend fun Exchange.answer() {
        // For caches, whether or not there are any preferences (RFC 7240 section 2).
        call.response.header(HttpHeaders.Vary, PREFER)
        val depth = call.depth(default = Int.MAX_VALUE)
        val resource = findReadable()
        val request = parsePropfind(call.receiveXml())
        val ancestors = if (request.ofAncestors == null) emptyList() else ancestorsOf(resource)
        val wantsLists = depth == 1 && resource.isCollection
        val lists = request.lists?.takeIf { wantsLists }?.let { MemberLists(it, urls, resources) }
        // If the collection cannot be read, this fails before the response starts, so that it can still set the status.
        resources.membersInParts(resource, depth) { members ->
            contentLocation(resource.isCollection)
            val style = answerStyle()
            val excludesRoot = depth > 0 && call.preferences.excludesRoot
            call.preferencesApplied(MINIMAL.takeIf { style.omitsMissing }, DEPTH_NOROOT.takeIf { excludesRoot })
            call.respondMultiStatus {
                suspend fun report(found: Described, wanted: PropertyRequest = request.properties) = write {
                    answer(found, style) { properties(wanted, found, omitMissing = style.omitsMissing) }
                }
                // The client asks for these because it needs them first.
                for (ancestor in ancestors) report(ancestor, request.ofAncestors ?: request.properties)
                if (!excludesRoot) report(resource)
                members.collect { part ->
                    resources.walk(part.items, recurse = depth > 1) { report(it) }
                    lists?.found(part.items)
                    if (!part.isLast) flush()
                }
                lists?.writeTo(this) { report(it) }
            }
        }
    }

    /** The collections that [resource] is in, from the root on, without those that the user may not see. */
    private suspend fun Exchange.ancestorsOf(resource: Described): List<Described> {
        val names = resource.path.segments
        val ancestors = names.indices.mapNotNull { resources.findIfReachable(ResourcePath(names.take(it))) }
        return ancestors.filter { it.isReadable }
    }
}
