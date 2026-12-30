package io.bouckaert.kdav.protocol.resource

import io.bouckaert.kdav.User
import io.bouckaert.kdav.protocol.access.principal.PrincipalFinder
import io.bouckaert.kdav.protocol.access.principal.PrincipalResource
import io.bouckaert.kdav.protocol.access.principal.Principals
import io.bouckaert.kdav.protocol.access.privilege.find
import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.property.LiveProperties
import io.bouckaert.kdav.protocol.url.Urls
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason

/** What a request by [user] can find: the resources in [store], and [principals]. */
internal class RequestResources(
    private val store: ResourceStore,
    private val principals: PrincipalFinder,
    private val urls: Urls,
    private val user: User?,
    private val live: LiveProperties<LocatedResource>,
) : Resources {
    override suspend fun find(path: ResourcePath): Described? {
        if (path.isWithin(Principals.ROOT)) return principals.find(path)
        return store.find(path, urls)?.let { describe(path, it) }
    }

    override suspend fun findIfReachable(path: ResourcePath): Described? = try {
        find(path)
    } catch (_: DavException) {
        null
    } catch (_: StoreException) {
        null
    }

    override fun describe(path: ResourcePath, resource: Resource): LocatedResource =
        LocatedResource(urls, user, path, resource, live)

    override suspend fun members(collection: Described): List<Described> =
        if (collection is PrincipalResource) principals.members(collection)
        else store.members(collection.path).map { describe(collection.path / it.name, it.resource) }

    override suspend fun walk(members: List<Described>, recurse: Boolean, visit: suspend (Described) -> Unit) {
        // An explicit stack, because the tree can be deeper than the call stack allows.
        val pending = ArrayDeque(members)
        while (pending.isNotEmpty()) {
            val member = pending.removeFirst()
            val isEntered = recurse && member.isCollection && member.isReadable
            // If it is not there anymore, it must not look as if there were nothing in it.
            val inside = if (isEntered) membersIfThere(member) ?: continue else emptyList()
            visit(member)
            pending.addAll(0, inside)
        }
    }

    /** What is in the [collection], or null if it has been moved or deleted since it was listed. */
    private suspend fun membersIfThere(collection: Described): List<Described>? = try {
        members(collection)
    } catch (e: StoreException) {
        when (e.reason) {
            Reason.NotFound -> null
            Reason.NotPermitted -> emptyList() // not anymore
            else -> throw e
        }
    }
}
