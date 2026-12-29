package io.bouckaert.kdav.protocol.access.privilege

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.User
import io.bouckaert.kdav.protocol.url.Target
import io.bouckaert.kdav.protocol.url.Urls
import io.bouckaert.kdav.storage.MemberException
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException

/** Checks what [user] may do in the [store], for one request. */
internal class UserRights(private val store: ResourceStore, private val user: User?, private val urls: Urls) : Rights {
    /** The privileges that the request has turned out to need so far. */
    private val needed = mutableListOf<MissingPrivilege>()

    override suspend fun require(target: Target, vararg privileges: Privilege) {
        requireNotDenied(target, *privileges) // whether or not there is anything there
        require(target, store.find(target.path, urls), *privileges)
    }

    override fun require(target: Target, resource: Resource?, vararg privileges: Privilege) {
        val href = urls.href(target.path, resource?.isCollection ?: target.hasTrailingSlash)
        requireNotDenied(href, privileges)
        if (resource == null) return
        needed += privileges.map { MissingPrivilege(href, it) }
        fail(href, privileges.filterNot { user.has(it, resource) })
    }

    override fun requireNotDenied(target: Target, vararg privileges: Privilege) =
        requireNotDenied(urls.href(target.path, target.hasTrailingSlash), privileges)

    private fun requireNotDenied(href: String, privileges: Array<out Privilege>) =
        fail(href, privileges.filter { user.isDenied(it) })

    private fun fail(href: String, missing: List<Privilege>) {
        if (missing.isEmpty()) return
        throw MissingPrivilegesException(missing.map { MissingPrivilege(href, it) }.distinct())
    }

    override fun expect(target: Target, privilege: Privilege) {
        needed.clear()
        needed += MissingPrivilege(urls.href(target.path, target.hasTrailingSlash), privilege)
    }

    override fun missing(refusal: StoreException): List<MissingPrivilege> {
        if (refusal is MemberException) {
            val collection = urls.href(refusal.member.path.parent, isCollection = true)
            return listOf(MissingPrivilege(collection, Privilege.Unbind))
        }
        return needed.filter { it.privilege != Privilege.ReadProperties.label }.ifEmpty { needed }.distinct()
    }
}
