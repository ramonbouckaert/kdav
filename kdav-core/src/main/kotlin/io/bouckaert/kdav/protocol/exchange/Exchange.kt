package io.bouckaert.kdav.protocol.exchange

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.User
import io.bouckaert.kdav.protocol.access.principal.Principals
import io.bouckaert.kdav.protocol.access.privilege.MissingPrivilegesException
import io.bouckaert.kdav.protocol.access.privilege.Rights
import io.bouckaert.kdav.protocol.access.privilege.find
import io.bouckaert.kdav.protocol.failure.notFound
import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.property.href
import io.bouckaert.kdav.protocol.resource.Resources
import io.bouckaert.kdav.protocol.url.Target
import io.bouckaert.kdav.protocol.url.Urls
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourceStore
import io.ktor.server.application.ApplicationCall

/** A request, with everything that it takes to answer it. */
internal class Exchange(
    val call: ApplicationCall,
    /** What the request is for. */
    val target: Target,
    val urls: Urls,
    /** Who sent the request, or null if nobody is logged in. */
    val user: User?,
    /** The resources, which it reads and changes as the [user]. */
    val store: ResourceStore,
    val rights: Rights,
    /** Everything with a URL, as the [user] sees it. */
    val resources: Resources,
    /** Every principal that the [user] can find. */
    val principals: Principals,
) {
    /** The same request, if its URL had no trailing slash. */
    fun withoutTrailingSlash(): Exchange =
        Exchange(call, target.withoutTrailingSlash(), urls, user, store, rights, resources, principals)

    /**
     * The target, which must exist, and for which the user must have all of [privileges]. A trailing slash is allowed
     * only on collections.
     */
    suspend fun find(vararg privileges: Privilege): Resource =
        findIfThere(*privileges)?.takeIf { target.canName(it.isCollection) } ?: notFound()

    /**
     * The target, which must exist, and which the user must be allowed to open. For a collection that is to list it,
     * and for anything else to read its content.
     */
    suspend fun findToOpen(): Resource {
        val resource = store.find(target.path, urls)
        val isCollection = resource?.isCollection ?: target.hasTrailingSlash
        rights.require(target, resource, if (isCollection) Privilege.ReadProperties else Privilege.ReadContent)
        return resource?.takeIf { target.canName(it.isCollection) } ?: notFound()
    }

    /** What is at the target, if anything is. The user must have all of [privileges] for that. */
    suspend fun findIfThere(vararg privileges: Privilege): Resource? {
        rights.requireNotDenied(target, *privileges) // whether or not there is anything there
        return store.find(target.path, urls).also { rights.require(target, it, *privileges) }
    }

    /** What is at the [target], which the user must be allowed to read. */
    suspend fun findReadable(target: Target = this.target): Described {
        rights.requireNotDenied(target, Privilege.ReadProperties)
        val resource = resources.find(target.path)?.takeIf { target.canName(it.isCollection) } ?: notFound()
        if (resource.isReadable) return resource
        throw MissingPrivilegesException(resource.href, Privilege.ReadProperties)
    }
}
