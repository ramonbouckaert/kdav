package io.bouckaert.kdav

import io.bouckaert.kdav.storage.Access
import io.bouckaert.kdav.storage.Grantee
import io.bouckaert.kdav.storage.Permissions
import io.bouckaert.kdav.storage.Resource
import io.ktor.http.HttpStatusCode
import org.w3c.dom.Element

private const val WRITE_ACL = "write-acl"

/** ZFS could store more, but only a few thousand bytes of a file's attributes are kept free for this. */
private const val MAX_ACES = 256

/** An abstract privilege is one that cannot be granted by itself (RFC 3744 section 5.3). */
private class SupportedPrivilege(
    val name: String,
    val description: String,
    val isAbstract: Boolean,
    vararg val parts: SupportedPrivilege,
)

private val read = SupportedPrivilege(
    "read", "Read, or list a collection", false,
    SupportedPrivilege("read-acl", "Read who has access", true),
    SupportedPrivilege("read-current-user-privilege-set", "Read what access you have", true),
)
private val everything = SupportedPrivilege(
    "all", "Everything", true,
    read,
    SupportedPrivilege(
        "write", "Change, or add to and remove from a collection", false,
        SupportedPrivilege("write-content", "Change the content", true),
        SupportedPrivilege("write-properties", "Change the properties", true),
        SupportedPrivilege("bind", "Add to a collection", true),
        SupportedPrivilege("unbind", "Remove from a collection", true),
    ),
    SupportedPrivilege(WRITE_ACL, "Change who has access. Only the owner can", false),
    SupportedPrivilege("unlock", "Remove another user's lock. Nobody can", true),
)

/** What can be done with a principal. */
private val onlyRead = SupportedPrivilege("all", "Everything", true, read)

/** Every privilege here, and whether it is abstract. */
private val supported: Map<String, Boolean> = buildMap {
    fun add(privilege: SupportedPrivilege) {
        put(privilege.name, privilege.isAbstract)
        privilege.parts.forEach { add(it) }
    }
    add(everything)
}

private val Access.privilege: String get() = if (this == Access.Read) "read" else "write"

/** RFC 3744 section 5.3. */
internal fun XmlWriter.supportedPrivileges(isPrincipal: Boolean) =
    supportedPrivilege(if (isPrincipal) onlyRead else everything)

private fun XmlWriter.supportedPrivilege(privilege: SupportedPrivilege) {
    element(dav("supported-privilege")) {
        privilege(privilege.name)
        if (privilege.isAbstract) element(dav("abstract"))
        raw("<D:description xml:lang=\"en\">${privilege.description}</D:description>")
        privilege.parts.forEach { supportedPrivilege(it) }
    }
}

private fun XmlWriter.privilege(name: String) = element(dav("privilege")) { element(dav(name)) }

/** What [user] may do with [resource], which can only include what is not abstract (RFC 3744 section 5.4). */
internal fun XmlWriter.currentPrivileges(user: User?, resource: Resource) {
    val canWrite = listOf(Privilege.WriteContent, Privilege.WriteProperties, Privilege.Bind, Privilege.Unbind)
        .none { user.isDenied(it) }
    if (user.has(Privilege.Read, resource)) privilege(Access.Read.privilege)
    if (canWrite && Access.Write in resource.access) privilege(Access.Write.privilege)
    if (user.has(Privilege.WriteAcl, resource)) privilege(WRITE_ACL)
}

/** What the user may do with a principal. */
internal fun XmlWriter.onlyReadPrivilege() = privilege(Access.Read.privilege)

/** Reports privileges that the user would need, each with the URL of what it is for (RFC 3744 section 7.1.1). */
internal fun XmlWriter.needPrivileges(missing: List<MissingPrivilege>) = element(dav("need-privileges")) {
    for ((href, privilege) in missing) {
        element(dav("resource")) {
            element(dav("href"), href)
            privilege(privilege)
        }
    }
}

/** Grants or denies [access] to [grantee] (RFC 3744 section 5.5). */
internal data class Ace(val grantee: Grantee, val isGrant: Boolean, val access: Set<Access>)

/**
 * The same permissions as an access control list, where the first ACE to match a user and a privilege decides (RFC 3744
 * section 6). With POSIX, someone's own permissions replace those of their groups and of everyone, and a deny ACE is
 * what says so. It is left out where it would make no difference.
 */
internal fun Permissions.aces(): List<Ace> {
    fun of(grantee: Grantee) = entries[grantee].orEmpty()
    val users = entries.keys.filter { it is Grantee.User && it.id != owner } // it never counts for the owner
    // Naming the owning group makes no difference unless that has more access.
    val groups = listOf(Grantee.OwningGroup) + entries.keys.filterIsInstance<Grantee.Group>()
        .filterNot { it.id == group && of(Grantee.OwningGroup).containsAll(of(it)) }
    val others = of(Grantee.Others)
    val shared = groups.flatMapTo(mutableSetOf()) { of(it) } + others
    val aces = mutableListOf<Ace>()
    for (person in listOf(Grantee.Owner) + users) {
        aces += Ace(person, true, of(person))
        aces += Ace(person, false, shared - of(person))
    }
    // Members of several groups have what any of them has, so nothing is denied until all of it has been granted.
    for (group in groups) aces += Ace(group, true, of(group))
    for (group in groups) aces += Ace(group, false, others - of(group))
    aces += Ace(Grantee.Others, true, others)
    return aces.filter { it.access.isNotEmpty() }
}

/**
 * The permissions that give everyone the access that [aces] do. If POSIX has none, this fails. The one thing that it
 * lets pass is a user who has an ACE of their own, and would get more from the ACE of a group that they are in. Whether
 * that is so can change, and POSIX looks only at their own.
 */
internal fun permissionsFor(aces: List<Ace>): Map<Grantee, Set<Access>> {
    val basic = listOf(Grantee.Owner, Grantee.OwningGroup, Grantee.Others)
    val result = (basic + aces.map { it.grantee }).associateWith { mutableSetOf<Access>() }
    for (access in Access.entries) {
        val relevant = aces.filter { access in it.access }
        val deciding = result.keys.associateWith { grantee ->
            relevant.indexOfFirst { it.grantee == grantee || it.grantee == Grantee.Others }
        }
        val firstDenied = deciding.filter { (grantee, index) ->
            val isGroup = grantee is Grantee.Group || grantee == Grantee.OwningGroup
            isGroup && index >= 0 && !relevant[index].isGrant && relevant[index].grantee == grantee
        }.values.minOrNull() ?: relevant.size
        for ((grantee, index) in deciding) {
            if (index < 0 || !relevant[index].isGrant) continue
            // They could be in that group too, and POSIX would still let them.
            if (grantee != Grantee.Others && firstDenied < index) refuse("no-ace-conflict")
            result.getValue(grantee) += access
        }
    }
    return result
}

/** The value of `DAV:acl`. Only what a request could change is not protected. */
internal fun XmlWriter.acl(permissions: Permissions, target: Target) {
    ace(Grantee.Owner, true, listOf(WRITE_ACL), target, isProtected = true)
    for (ace in permissions.aces()) ace(ace.grantee, ace.isGrant, ace.access.sorted().map { it.privilege }, target)
}

/** The value of `DAV:acl` for a principal, which can only be read. */
internal fun XmlWriter.principalAcl(target: Target) =
    ace(Grantee.Others, true, listOf(Access.Read.privilege), target, isProtected = true)

private fun XmlWriter.ace(
    grantee: Grantee,
    isGrant: Boolean,
    privileges: List<String>,
    target: Target,
    isProtected: Boolean = false,
) = element(dav("ace")) {
    element(dav("principal")) {
        when (grantee) {
            Grantee.Owner -> element(dav("property")) { element(OWNER) }
            Grantee.OwningGroup -> element(dav("property")) { element(GROUP) }
            Grantee.Others -> element(dav("all"))
            is Grantee.Named -> href(grantee, target)
        }
    }
    element(dav(if (isGrant) "grant" else "deny")) { for (name in privileges) privilege(name) }
    if (isProtected) element(dav("protected"))
}

internal fun XmlWriter.href(principal: Grantee.Named, target: Target) =
    element(dav("href"), target.href(Principals.pathOf(principal), isCollection = false))

private fun refuse(condition: String): Nothing = throw DavException(HttpStatusCode.Forbidden, condition)

/** The body of an ACL request (RFC 3744 section 8.1), sent to [target] on [host]. */
internal class AclRequest(body: ByteArray, private val target: Target, private val host: String) {
    private class RequestedAce(element: Element) {
        private val whom = element.childElements.singleOf("principal", "invert")
        private val what = element.childElements.singleOf("grant", "deny")
        val isInverted = whom.qName == dav("invert")
        val isGrant = what.qName == dav("grant")

        /** Whether it claims to be an ACE that a request cannot change. */
        val isMarked = element.child(dav("protected")) != null || element.child(dav("inherited")) != null
        val principal: Element? = if (isInverted) null else whom.childElements.singleOf(*PRINCIPALS)

        /** The property that identifies the principal, if that is how it is identified. */
        val property: Element? = principal?.takeIf { it.qName == dav("property") }
            ?.let { it.childElements.singleOrNull() ?: throw DavException(HttpStatusCode.BadRequest) }
        val privileges = what.childElements.filter { it.qName == dav("privilege") }
            .flatMap { it.childElements.ifEmpty { throw DavException(HttpStatusCode.BadRequest) } }
            .map { it.qName }
            .ifEmpty { throw DavException(HttpStatusCode.BadRequest) }
    }

    private val aces: List<RequestedAce>

    init {
        val root = parseXml(body)
        if (root.qName != dav("acl")) throw DavException(HttpStatusCode.BadRequest)
        aces = root.childElements.filter { it.qName == dav("ace") }.map { RequestedAce(it) }
    }

    /** What to change the [current] permissions to, if this server can do what the request asks for. */
    fun permissions(current: Permissions, principals: Principals): Map<Grantee, Set<Access>> {
        if (aces.size > MAX_ACES) refuse("limited-number-of-aces")
        return permissionsFor(aces.mapNotNull { ace(it, current, principals) })
    }

    /** Null for the ACE that lets the owner change the list, because that is always there. */
    private fun ace(requested: RequestedAce, current: Permissions, principals: Principals): Ace? {
        if (requested.isInverted) refuse("no-invert")
        val grantee = grantee(requested, current, principals)
        val access = requested.privileges.mapNotNullTo(mutableSetOf()) { name ->
            when {
                name.namespaceURI != DAV_NAMESPACE -> refuse("not-supported-privilege")
                name.localPart == WRITE_ACL && grantee == Grantee.Owner ->
                    if (requested.isGrant) null else refuse("no-protected-ace-conflict")
                name.localPart == WRITE_ACL -> refuse("no-ace-conflict")
                else -> Access.entries.find { it.privilege == name.localPart }
                    ?: refuse(if (supported[name.localPart] == true) "no-abstract" else "not-supported-privilege")
            }
        }
        if (access.isEmpty()) return null
        if (requested.isMarked) refuse("no-ace-conflict")
        return Ace(grantee, requested.isGrant, access)
    }

    private fun grantee(requested: RequestedAce, current: Permissions, principals: Principals): Grantee {
        val principal = checkNotNull(requested.principal)
        return when (principal.qName) {
            dav("all") -> Grantee.Others
            dav("property") -> when (requested.property?.qName) {
                OWNER -> Grantee.Owner
                GROUP -> Grantee.OwningGroup
                else -> refuse("allowed-principal")
            }
            dav("href") -> {
                val named = principal(principal.textContent.trim())
                val isAllowed = principals.isKnown(named) || named in current.entries
                when {
                    named == Grantee.User(current.owner) -> Grantee.Owner
                    isAllowed || named == Grantee.Group(current.group) -> named
                    else -> refuse("allowed-principal")
                }
            }
            else -> refuse("allowed-principal") // POSIX cannot tell these from everyone else
        }
    }

    private fun principal(url: String): Grantee.Named {
        val found = try {
            target.resolve(url, host)
        } catch (_: DavException) {
            null
        }
        return found?.takeUnless { it.hasTrailingSlash }?.let { Principals.at(it.path) }
            ?: refuse("recognized-principal")
    }

    private companion object {
        val PRINCIPALS = arrayOf("href", "all", "authenticated", "unauthenticated", "property", "self")

        /** The only one of the `DAV:` elements called [names], ignoring any others (RFC 4918 section 17). */
        fun List<Element>.singleOf(vararg names: String): Element =
            filter { element -> names.any { dav(it) == element.qName } }.singleOrNull()
                ?: throw DavException(HttpStatusCode.BadRequest)
    }
}
