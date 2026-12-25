package io.bouckaert.kdav.protocol.access.acl

import io.bouckaert.kdav.protocol.failure.forbidden
import io.bouckaert.kdav.storage.Access
import io.bouckaert.kdav.storage.Grantee
import io.bouckaert.kdav.storage.Permissions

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
            if (grantee != Grantee.Others && firstDenied < index) forbidden("no-ace-conflict")
            result.getValue(grantee) += access
        }
    }
    return result
}
