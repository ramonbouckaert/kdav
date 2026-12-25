package io.bouckaert.kdav.protocol.search

import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.resource.LocatedResource
import io.bouckaert.kdav.protocol.resource.Resources
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take

/** Carries out a [query] in these [places]. */
internal class Search(
    private val resources: Resources,
    private val query: SearchRequest.Query,
    private val places: List<SearchPlace>,
) {
    /** What has been found already that might come up again, by path and by ID. */
    private val found = HashSet<Any>()

    /** Passes what it finds to [report]. The result is false if there is more than kdav can put in order. */
    suspend fun run(report: suspend (Described) -> Unit): Boolean {
        if (query.order == null || query.limit == 0) {
            matches(query.limit).collect { report(it) }
            return true
        }
        val sorted = SortedResults(query.order, minOf(query.limit, MAX_SORTED))
        matches(Int.MAX_VALUE).collect { sorted.add(it) }
        // All of them at once could be too much for the memory, so only their paths were kept.
        for (path in sorted.paths()) resources.findIfReachable(path)?.let { report(it) }
        return sorted.isComplete || query.limit <= MAX_SORTED
    }

    private fun matches(limit: Int): Flow<Described> {
        if (limit == 0) return emptyFlow()
        return candidates().filter { (query.condition == null || query.condition.test(it) == true) && isNew(it) }
            .take(limit)
    }

    private fun candidates(): Flow<Described> = flow {
        for (place in places) {
            suspend fun visit(resource: Described) {
                emit(resource)
                val isFile = resource is LocatedResource && !resource.isCollection && resource.version == null
                if (place.scope.includesVersions && isFile && resource.isReadable) {
                    resources.versions(resource).forEach { emit(it) }
                }
            }
            visit(place.resource)
            resources.walk(place.members, recurse = place.scope.depth > 1) { visit(it) }
        }
    }

    /** Whether this is not one that has been found already, at this or another URL (RFC 5323 section 2.3). */
    private fun isNew(resource: Described): Boolean {
        val file = (resource as? LocatedResource)?.resource
        val id = if (file?.hasOtherBindings == true) file.id else null
        return (places.size == 1 || found.add(resource.path)) && (id == null || found.add(id))
    }

    private companion object {
        const val MAX_SORTED = 100_000
    }
}
