package io.bouckaert.kdav.storage

/** What someone can be allowed to do. With a collection, that is to list its members, and to add and remove them. */
public enum class Access { Read, Write }

/** Who a permission is for. */
public sealed interface Grantee {
    /** A Linux user or group, by its number. */
    public sealed interface Named : Grantee {
        public val id: Int
    }

    public data object Owner : Grantee
    public data class User(override val id: Int) : Named

    /** The group that the resource belongs to. */
    public data object OwningGroup : Grantee
    public data class Group(override val id: Int) : Named

    /** Everyone that no other permission is for. */
    public data object Others : Grantee
}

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
