package io.bouckaert.kdav.protocol.search

import io.bouckaert.kdav.protocol.property.PropertyRequest
import io.bouckaert.kdav.protocol.search.condition.Condition

/** The body of a SEARCH (RFC 5323 section 2.2.2). */
internal sealed class SearchRequest(val scopes: List<SearchScope>) {
    /** Asks what queries can have in them (section 4). */
    class Discovery(scopes: List<SearchScope>) : SearchRequest(scopes)

    /** Asks for the [properties] of everything that meets the [condition], if there is one. */
    class Query(
        scopes: List<SearchScope>,
        val properties: PropertyRequest,
        val condition: Condition?,
        val order: SortOrder?,
        val limit: Int,
    ) : SearchRequest(scopes)
}
