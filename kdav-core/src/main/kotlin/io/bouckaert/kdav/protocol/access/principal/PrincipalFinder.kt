package io.bouckaert.kdav.protocol.access.principal

import io.bouckaert.kdav.User
import io.bouckaert.kdav.protocol.property.LiveProperties
import io.bouckaert.kdav.protocol.url.Urls
import io.bouckaert.kdav.storage.Grantee
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.uri.uuid
import java.util.UUID

/** Finds principals by their URLs, and describes them as [user] sees them. */
internal class PrincipalFinder(
    private val store: ResourceStore,
    principals: Lazy<Principals>,
    private val urls: Urls,
    private val user: User?,
    private val live: LiveProperties<PrincipalResource>,
) {
    private val principals by principals

    /** Identifies the root of the store for all time. */
    private var rootId: UUID? = null

    /** What is at [path], which can also be one of the collections. */
    suspend fun find(path: ResourcePath): PrincipalResource? {
        val principal = Principals.at(path)
        val isCollection = path == Principals.USERS || path == Principals.GROUPS
        return if (principal != null || isCollection) describe(path, principal) else null
    }

    suspend fun members(collection: PrincipalResource): List<PrincipalResource> =
        principals.members(collection.path).map { describe(Principals.pathOf(it), it) }

    private suspend fun describe(path: ResourcePath, principal: Grantee.Named?) =
        PrincipalResource(urls, user, path, principal, principals, id(path), live)

    private suspend fun id(path: ResourcePath): UUID? {
        val root = rootId ?: store.find(ResourcePath(emptyList()))?.id?.also { rootId = it }
        return root?.let { uuid(it, path.segments.joinToString("/").toByteArray()) }
    }
}
