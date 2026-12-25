package io.bouckaert.kdav

import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.Version
import io.bouckaert.kdav.storage.zfs.uuid
import java.util.UUID

/** What a request for [target] by [user] can find: the resources in [store], and principals. */
internal class Resources(
    private val store: ResourceStore,
    private val principals: Principals,
    private val user: User?,
    private val target: Target,
) {
    /** Identifies the root of the store for all time. */
    private var rootId: UUID? = null

    suspend fun find(path: ResourcePath): Described? {
        VersionPath.parse(path)?.let { version -> return store.version(version)?.let { located(path, it) } }
        if (!path.isWithin(Principals.ROOT)) {
            return store.find(path, target)?.let { LocatedResource(target, path, it, user) }
        }
        val principal = Principals.at(path)
        return when {
            principal != null -> principalResource(target, principal, principals, principalId(path))
            path == Principals.USERS || path == Principals.GROUPS ->
                principalCollection(target, path, principals, principalId(path))
            else -> null
        }
    }

    /** Null if there is nothing at [path] now, or the user may not look there. */
    suspend fun findIfReachable(path: ResourcePath): Described? = try {
        find(path)
    } catch (_: DavException) {
        null
    } catch (_: StoreException) {
        null
    }

    /** Every version of a file, given one of them or the file itself. Empty if it is not under version control. */
    suspend fun versions(resource: LocatedResource): List<LocatedResource> {
        val path = VersionPath.parse(resource.path)
        val versions = if (path == null) resource.resource.versions?.all.orEmpty() else store.versions(path)
        return versions.map { located(VersionPath(path?.file ?: resource.path, it.id).path, it) }
    }

    private fun located(path: ResourcePath, version: Version) =
        LocatedResource(target, path, version.resource, user, version)

    suspend fun members(collection: Described): List<Described> =
        if (collection is PrincipalResource) {
            principals.members(collection.path).map {
                principalResource(target, it, principals, principalId(Principals.pathOf(it)))
            }
        } else {
            store.members(collection.path)
                .map { LocatedResource(target, collection.path / it.name, it.resource, user) }
        }

    /** Visits [members], and with [recurse] everything beneath them, parents first. */
    suspend fun walk(members: List<Described>, recurse: Boolean, visit: suspend (Described) -> Unit) {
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

    private suspend fun principalId(path: ResourcePath): UUID? {
        val root = rootId ?: store.find(ResourcePath(emptyList()))?.id?.also { rootId = it }
        return root?.let { uuid(it, path.segments.joinToString("/").toByteArray()) }
    }
}

/** Finds a resource or a version, or says which collection on the way there the user may not look in. */
internal suspend fun ResourceStore.find(path: ResourcePath, target: Target): Resource? = try {
    VersionPath.parse(path)?.let { version(it)?.resource } ?: find(path)
} catch (e: StoreException) {
    if (e.reason != Reason.NotPermitted) throw e
    val found = generateSequence(path) { if (it.isRoot) null else it.parent }.drop(1).toList()
        .firstOrNull { isFound(it) } ?: throw e
    throw MissingPrivilegesException(
        listOf(MissingPrivilege(target.href(found, isCollection = true), Privilege.Read.label)),
    )
}

private suspend fun ResourceStore.isFound(path: ResourcePath): Boolean = try {
    find(path) != null
} catch (_: StoreException) {
    false
}
