package io.bouckaert.kdav.protocol.resource

import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath

/** Everything that a request can find by its URL: resources in the store, versions of files, and principals. */
internal interface Resources {
    suspend fun find(path: ResourcePath): Described?

    /** Null if there is nothing at [path] now, or the user may not look there. */
    suspend fun findIfReachable(path: ResourcePath): Described?

    /** The [resource] that is known to be at [path]. */
    fun describe(path: ResourcePath, resource: Resource): LocatedResource

    /** Every version of a file, given one of them or the file itself. Empty if it is not under version control. */
    suspend fun versions(resource: LocatedResource): List<LocatedResource>

    suspend fun members(collection: Described): List<Described>

    /** Visits [members], and with [recurse] everything beneath them, parents first. */
    suspend fun walk(members: List<Described>, recurse: Boolean, visit: suspend (Described) -> Unit)
}
