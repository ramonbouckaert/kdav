package io.bouckaert.kdav.protocol.search

import io.bouckaert.kdav.protocol.property.PropertyRequest
import io.bouckaert.kdav.protocol.search.condition.Condition

/** The body of a SEARCH (RFC 5323 section 2.2.2). */
internal sealed class SearchRequest(val scopes: List<Scope>) {
    /** Asks what queries can have in them (section 4). */
    class Discovery(scopes: List<Scope>) : SearchRequest(scopes)

    /** Asks for the [properties] of everything that meets the [condition], if there is one. */
    class Query(
        scopes: List<Scope>,
        val properties: PropertyRequest,
        val condition: Condition?,
        val order: SortOrder?,
        val limit: Int,
    ) : SearchRequest(scopes)

    /** Where to search (RFC 5323 section 5.4). */
    class Scope(val href: String, val depth: Int) {
        /** Whether this has everything in it that the [other] has, if they start at the same resource. */
        fun covers(other: Scope): Boolean = depth >= other.depth
    }
}
