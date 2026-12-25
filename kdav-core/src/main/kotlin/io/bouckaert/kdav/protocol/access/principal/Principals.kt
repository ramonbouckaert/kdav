package io.bouckaert.kdav.protocol.access.principal

import io.bouckaert.kdav.storage.Grantee
import io.bouckaert.kdav.storage.RESERVED_PREFIX
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.SystemUser

/**
 * Linux users and groups, which are resources (RFC 3744 section 2) because file permissions can refer to them. Users of
 * kdav who share a Linux user also share a principal.
 *
 * Whoever is logged in, as [current], can find the [known] users and themselves, and the groups that these are in.
 * Anyone else has a URL too, because files can belong to them, but it tells nothing more than their number.
 */
internal class Principals(known: Collection<SystemUser>, current: SystemUser?) {
    // Most requests need neither of these.
    private val users by lazy {
        if (current == null) emptyList() else (listOf(current) + known).distinctBy { it.id }
    }
    private val groups by lazy { users.flatMap { it.groups }.distinctBy { it.id } }

    /** The user who sent the request, or null if they are not logged in. */
    val current: Grantee.User? = current?.let { Grantee.User(it.id) }

    /** The users and groups that can be found in the collection at [path]. */
    fun members(path: ResourcePath): List<Grantee.Named> = when (path) {
        USERS -> users.sortedBy { it.name }.map { Grantee.User(it.id) }
        GROUPS -> groups.sortedBy { it.name }.map { Grantee.Group(it.id) }
        else -> emptyList()
    }

    fun isKnown(principal: Grantee.Named): Boolean = knownName(principal) != null

    fun name(principal: Grantee.Named): String = knownName(principal) ?: principal.id.toUInt().toString()

    private fun knownName(principal: Grantee.Named) = when (principal) {
        is Grantee.User -> users.find { it.id == principal.id }?.name
        is Grantee.Group -> groups.find { it.id == principal.id }?.name
    }

    /** The groups that [principal] is a direct member of. Linux groups cannot be in other groups. */
    fun groupsOf(principal: Grantee.Named): List<Grantee.Group> =
        users.find { Grantee.User(it.id) == principal }?.groups.orEmpty().map { Grantee.Group(it.id) }

    /** The members of [group] that can be found. */
    fun membersOf(group: Grantee.Group): List<Grantee.User> =
        users.filter { user -> user.groups.any { it.id == group.id } }.map { Grantee.User(it.id) }

    /** Whether [principal] is the current user, or a group that they are in. */
    fun isCurrent(principal: Grantee.Named): Boolean =
        current != null && (principal == current || principal in groupsOf(current))

    companion object {
        /** Every principal is beneath this. It is not a resource itself, and no collection lists it. */
        val ROOT = ResourcePath(listOf(RESERVED_PREFIX + "principals"))
        val USERS = ROOT / "users"
        val GROUPS = ROOT / "groups"

        /** By number, like POSIX ACLs, so a new name does not break any URLs. */
        fun pathOf(principal: Grantee.Named): ResourcePath =
            (if (principal is Grantee.User) USERS else GROUPS) / principal.id.toUInt().toString()

        /** The user or group whose URL leads to [path], if it can be one. */
        fun at(path: ResourcePath): Grantee.Named? {
            if (path.isRoot) return null
            // The highest number means that there is no user or group.
            val id = path.name.toUIntOrNull()?.takeIf { it.toString() == path.name && it != UInt.MAX_VALUE }?.toInt()
            return when {
                id == null -> null
                path.parent == USERS -> Grantee.User(id)
                path.parent == GROUPS -> Grantee.Group(id)
                else -> null
            }
        }
    }
}
