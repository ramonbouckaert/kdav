package io.bouckaert.kdav.protocol.search

import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.response.response
import io.bouckaert.kdav.protocol.response.status
import io.bouckaert.kdav.protocol.url.Target
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.uri.UriReference
import io.bouckaert.kdav.xml.Write
import io.ktor.http.HttpStatusCode

/** Finds the [scopes] before the response starts, so that a problem with them can still set the status. */
internal suspend fun Exchange.searchPlaces(scopes: List<SearchRequest.Scope>): List<Search.Place> {
    val problems = mutableListOf<Pair<SearchRequest.Scope, HttpStatusCode>>()
    val places = mutableMapOf<ResourcePath, List<Search.Place>>()
    // The ones that go deepest first, so that others with the same URL have nothing to add.
    for (scope in scopes.sortedByDescending { it.depth }) {
        try {
            val resource = findReadable(resolve(scope.href))
            val others = places[resource.path].orEmpty()
            if (others.any { it.scope.covers(scope) }) continue
            val members = resources.membersWithin(resource, scope.depth)
            places[resource.path] = others + Search.Place(scope, resource, members)
        } catch (e: DavException) {
            problems += scope to e.status
        } catch (e: StoreException) {
            problems += scope to e.reason.status
        }
    }
    if (problems.isNotEmpty()) throw InvalidScopesException(problems)
    return places.values.flatten()
}

/** What a [reference] in the body of the request means (RFC 5323 section 5.4.1). */
private fun Exchange.resolve(reference: String): Target {
    val base = UriReference.parse(urls.server + urls.href(target.path, target.hasTrailingSlash))
    val url = UriReference.parse(reference)?.resolve(checkNotNull(base)) ?: badRequest()
    val isHttp = listOf("http://", "https://").any { url.startsWith(it, ignoreCase = true) }
    return (if (isHttp) urls.resolve(url) else null) ?: throw DavException(HttpStatusCode.BadGateway)
}

/** Some of the scopes cannot be searched: these, with the reason. */
private class InvalidScopesException(private val scopes: List<Pair<SearchRequest.Scope, HttpStatusCode>>) :
    DavException(HttpStatusCode.Conflict, "search-scope-valid") {
    override val details: Write
        get() = { for ((scope, status) in scopes) response(scope.href) { status(status) } }
}
