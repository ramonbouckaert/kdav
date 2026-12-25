package io.bouckaert.kdav.protocol.search

/** Where to search (RFC 5323 section 5.4). */
internal class SearchScope(val href: String, val depth: Int, val includesVersions: Boolean) {
    /** Whether this has everything in it that the [other] has, if they start at the same resource. */
    fun covers(other: SearchScope): Boolean =
        depth >= other.depth && (includesVersions || !other.includesVersions)
}
