package io.bouckaert.kdav.protocol.access.acl

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.User
import io.bouckaert.kdav.protocol.access.principal.href
import io.bouckaert.kdav.protocol.access.privilege.has
import io.bouckaert.kdav.protocol.access.privilege.privilege
import io.bouckaert.kdav.protocol.url.Urls
import io.bouckaert.kdav.storage.Access
import io.bouckaert.kdav.storage.Grantee
import io.bouckaert.kdav.storage.Permissions
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.xml.XmlWriter
import io.bouckaert.kdav.xml.dav

internal val OWNER = dav("owner")
internal val GROUP = dav("group")

/** Describes a [privilege] and everything in it (RFC 3744 section 5.3). */
internal fun XmlWriter.supportedPrivilege(privilege: SupportedPrivilege) {
    element(dav("supported-privilege")) {
        privilege(privilege.name)
        if (privilege.isAbstract) element(dav("abstract"))
        element(dav("description"), privilege.description, mapOf("xml:lang" to "en"))
        privilege.parts.forEach { supportedPrivilege(it) }
    }
}

/** What [user] may do with [resource], which can only include what is not abstract (RFC 3744 section 5.4). */
internal fun XmlWriter.currentPrivileges(user: User?, resource: Resource) {
    val canWrite = resource.allowed
        .containsAll(listOf(Privilege.WriteContent, Privilege.WriteProperties, Privilege.Bind, Privilege.Unbind))
    val canRead = user.has(Privilege.ReadProperties, resource) &&
        (resource.isCollection || user.has(Privilege.ReadContent, resource))
    if (canRead) privilege(Access.Read.privilege)
    if (canWrite && Access.Write in resource.access) privilege(Access.Write.privilege)
    if (user.has(Privilege.WriteAcl, resource)) privilege(Privilege.WriteAcl.label)
}

/** The value of `DAV:acl`. Only what a request could change is not protected. */
internal fun XmlWriter.acl(permissions: Permissions, urls: Urls) {
    ace(Grantee.Owner, true, listOf(Privilege.WriteAcl.label), urls, isProtected = true)
    for (ace in permissions.aces()) ace(ace.grantee, ace.isGrant, ace.access.sorted().map { it.privilege }, urls)
}

/** The value of `DAV:acl` for a principal, which can only be read. */
internal fun XmlWriter.principalAcl(urls: Urls) =
    ace(Grantee.Others, true, listOf(Access.Read.privilege), urls, isProtected = true)

private fun XmlWriter.ace(
    grantee: Grantee,
    isGrant: Boolean,
    privileges: List<String>,
    urls: Urls,
    isProtected: Boolean = false,
) = element(dav("ace")) {
    element(dav("principal")) {
        when (grantee) {
            Grantee.Owner -> element(dav("property")) { element(OWNER) }
            Grantee.OwningGroup -> element(dav("property")) { element(GROUP) }
            Grantee.Others -> element(dav("all"))
            is Grantee.Named -> href(grantee, urls)
        }
    }
    element(dav(if (isGrant) "grant" else "deny")) { for (name in privileges) privilege(name) }
    if (isProtected) element(dav("protected"))
}
