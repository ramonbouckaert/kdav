package io.bouckaert.kdav.storage

/**
 * Who may do what with a resource. This works like a POSIX ACL: only one of the [entries] counts for the owner, and
 * for a user who has one of their own. Members of the groups may do what any of their groups may. [Grantee.Others] is
 * for everyone else.
 */
public class Permissions(
    /** The numbers of the Linux user and group that the resource belongs to. */
    public val owner: Int,
    public val group: Int,
    public val entries: Map<Grantee, Set<Access>>,
)
