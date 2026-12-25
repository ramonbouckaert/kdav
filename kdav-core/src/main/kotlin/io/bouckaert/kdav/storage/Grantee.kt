package io.bouckaert.kdav.storage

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
