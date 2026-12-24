package io.bouckaert.kdav

import io.bouckaert.kdav.storage.RESERVED_PREFIX
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.SystemUser
import io.bouckaert.kdav.storage.zfs.uuid
import java.util.UUID

/**
 * A Linux user or group as a resource (RFC 3744 section 2), because those are what file permissions can refer to.
 * Users of kdav who share a Linux user also share a principal. [groups] are the ones that it is a direct member of.
 */
internal class Principal private constructor(
    val path: ResourcePath,
    val name: String,
    val groups: List<Principal>,
) {
    constructor(user: SystemUser) : this(
        pathOf("users", user.id),
        user.name,
        user.groups.map { Principal(pathOf("groups", it.id), it.name, emptyList()) },
    )

    /** Finds a principal that this user can see: themselves, and the groups that they are in. */
    fun find(path: ResourcePath): Principal? = (groups + this).find { it.path == path }

    /** Identifies this principal for all time, given the ID of the store's [root]. */
    fun idOn(root: UUID): UUID = uuid(root, path.segments.joinToString("/").toByteArray())

    companion object {
        /** Every principal is beneath this. It is not a resource itself, and no collection lists it. */
        val ROOT = ResourcePath(listOf(RESERVED_PREFIX + "principals"))

        /** By number, like POSIX ACLs, so a new name does not break any URLs. */
        private fun pathOf(kind: String, id: Int) = ROOT / kind / id.toUInt().toString()
    }
}
