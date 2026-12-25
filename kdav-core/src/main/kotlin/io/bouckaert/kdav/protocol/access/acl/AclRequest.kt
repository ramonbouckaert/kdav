package io.bouckaert.kdav.protocol.access.acl

import io.bouckaert.kdav.protocol.access.principal.Principals
import io.bouckaert.kdav.protocol.failure.forbidden
import io.bouckaert.kdav.protocol.http.parseXml
import io.bouckaert.kdav.protocol.url.Urls
import io.bouckaert.kdav.storage.Access
import io.bouckaert.kdav.storage.Grantee
import io.bouckaert.kdav.storage.Permissions
import io.bouckaert.kdav.xml.DAV_NAMESPACE
import io.bouckaert.kdav.xml.childElements
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.qName

/** The body of an ACL request (RFC 3744 section 8.1). */
internal class AclRequest(body: ByteArray, private val urls: Urls) {
    private val aces =
        parseXml(body, "acl").childElements.filter { it.qName == dav("ace") }.map { RequestedAce(it) }

    /** What to change the [current] permissions to, if this server can do what the request asks for. */
    fun permissions(current: Permissions, principals: Principals): Map<Grantee, Set<Access>> {
        if (aces.size > MAX_ACES) forbidden("limited-number-of-aces")
        return permissionsFor(aces.mapNotNull { ace(it, current, principals) })
    }

    /** Null for the ACE that lets the owner change the list, because that is always there. */
    private fun ace(requested: RequestedAce, current: Permissions, principals: Principals): Ace? {
        if (requested.isInverted) forbidden("no-invert")
        val grantee = grantee(requested, current, principals)
        val access = requested.privileges.mapNotNullTo(mutableSetOf()) { name ->
            val isAboutAcl = name.localPart == SupportedPrivileges.WRITE_ACL
            when {
                name.namespaceURI != DAV_NAMESPACE -> forbidden("not-supported-privilege")
                isAboutAcl && grantee == Grantee.Owner ->
                    if (requested.isGrant) null else forbidden("no-protected-ace-conflict")
                isAboutAcl -> forbidden("no-ace-conflict")
                else -> Access.entries.find { it.privilege == name.localPart } ?: refuse(name.localPart)
            }
        }
        if (access.isEmpty()) return null
        if (requested.isMarked) forbidden("no-ace-conflict")
        return Ace(grantee, requested.isGrant, access)
    }

    private fun refuse(privilege: String): Nothing {
        val isAbstract = SupportedPrivileges.isAbstract(privilege) == true
        forbidden(if (isAbstract) "no-abstract" else "not-supported-privilege")
    }

    private fun grantee(requested: RequestedAce, current: Permissions, principals: Principals): Grantee {
        val principal = checkNotNull(requested.principal)
        return when (principal.qName) {
            dav("all") -> Grantee.Others
            dav("property") -> when (requested.property?.qName) {
                OWNER -> Grantee.Owner
                GROUP -> Grantee.OwningGroup
                else -> forbidden(NOT_ALLOWED)
            }
            dav("href") -> {
                val named = principal(principal.textContent.trim())
                val isAllowed = principals.isKnown(named) || named in current.entries
                when {
                    named == Grantee.User(current.owner) -> Grantee.Owner
                    isAllowed || named == Grantee.Group(current.group) -> named
                    else -> forbidden(NOT_ALLOWED)
                }
            }
            else -> forbidden(NOT_ALLOWED) // POSIX cannot tell these from everyone else
        }
    }

    private fun principal(url: String): Grantee.Named =
        urls.resolveIfValid(url)?.takeUnless { it.hasTrailingSlash }?.let { Principals.at(it.path) }
            ?: forbidden("recognized-principal")

    private companion object {
        /** ZFS could store more, but only a few thousand bytes of a file's attributes are kept free for this. */
        const val MAX_ACES = 256

        /** The condition for a principal that exists, but cannot be in an ACE. */
        const val NOT_ALLOWED = "allowed-principal"
    }
}
