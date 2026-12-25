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
import io.bouckaert.kdav.protocol.url.VersionPath
import io.bouckaert.kdav.protocol.url.version
import io.bouckaert.kdav.protocol.url.versions
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.Version

/** What a request by [user] can find: the resources in [store], and [principals]. */
internal class RequestResources(
    private val store: ResourceStore,
    private val principals: PrincipalFinder,
    private val urls: Urls,
    private val user: User?,
    private val live: LiveProperties<LocatedResource>,
) : Resources {
    override suspend fun find(path: ResourcePath): Described? {
        VersionPath.parse(path)?.let { version -> return store.version(version)?.let { describe(path, it) } }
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

    override suspend fun versions(resource: LocatedResource): List<LocatedResource> {
        val path = VersionPath.parse(resource.path)
        val versions = if (path == null) resource.resource.versions?.all.orEmpty() else store.versions(path)
        return versions.map { describe(VersionPath(resource.file, it.id).path, it) }
    }

    override fun describe(path: ResourcePath, resource: Resource): LocatedResource =
        LocatedResource(urls, user, path, resource, version = null, live)

    private fun describe(path: ResourcePath, version: Version) =
        LocatedResource(urls, user, path, version.resource, version, live)

    override suspend fun members(collection: Described): List<Described> =
        if (collection is PrincipalResource) principals.members(collection)
        else store.members(collection.path).map { describe(collection.path / it.name, it.resource) }

    override suspend fun walk(members: List<Described>, recurse: Boolean, visit: suspend (Described) -> Unit) {
        // An explicit stack, because the tree can be deeper than the call stack allows.
        val pending = ArrayDeque(members)
        while (pending.isNotEmpty()) {
            val member = pending.removeFirst()
            visit(member)
            if (recurse && member.isCollection && member.isReadable) pending.addAll(0, membersIfReadable(member))
        }
    }

    private suspend fun membersIfReadable(collection: Described): List<Described> = try {
        members(collection)
    } catch (_: StoreException) {
        emptyList() // unreadable, or deleted since it was listed
    }
}
