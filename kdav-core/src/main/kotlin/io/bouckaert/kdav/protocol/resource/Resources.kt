package io.bouckaert.kdav.protocol.resource

import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.storage.Part
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.takeWhile

/** Everything that a request can find by its URL: resources in the store, and principals. */
internal interface Resources {
    suspend fun find(path: ResourcePath): Described?

    /** Null if there is nothing at [path] now, or the user may not look there. */
    suspend fun findIfReachable(path: ResourcePath): Described?

    /** The [resource] that is known to be at [path]. */
    fun describe(path: ResourcePath, resource: Resource): LocatedResource

    suspend fun members(collection: Described): List<Described>

    /** The members of [resource] if a request with this [depth] is for them too, and if it is a collection. */
    suspend fun membersWithin(resource: Described, depth: Int): List<Described> =
        if (resource.isCollection && depth > 0) members(resource) else emptyList()

    /**
     * Like [membersWithin], but runs [use] with parts of them, like [ResourceStore.membersInParts]. If they cannot be
     * listed, this fails before that.
     */
    suspend fun membersInParts(
        resource: Described,
        depth: Int,
        use: suspend (parts: Flow<Part<Described>>) -> Unit,
    )

    /** All members of the [collection] if there are up to [max], and otherwise a few more than so many. */
    suspend fun firstMembers(collection: Described, max: Int): List<Described> = buildList {
        membersInParts(collection, depth = 1) { parts -> parts.takeWhile { size <= max }.collect { addAll(it.items) } }
    }

    /**
     * Visits [members], and with [recurse] everything beneath them, parents first. What is moved or deleted in the
     * meantime is not visited, unless that was before.
     */
    suspend fun walk(members: List<Described>, recurse: Boolean, visit: suspend (Described) -> Unit)
}
