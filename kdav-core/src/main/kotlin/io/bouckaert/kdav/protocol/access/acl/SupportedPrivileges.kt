package io.bouckaert.kdav.protocol.access.acl

import io.bouckaert.kdav.storage.Access

/** The privileges that there are. Each has others in it. */
internal object SupportedPrivileges {
    const val WRITE_ACL = "write-acl"

    private val read = SupportedPrivilege(
        "read", "Read, or list a collection", false,
        SupportedPrivilege("read-acl", "Read who has access", true),
        SupportedPrivilege("read-current-user-privilege-set", "Read what access you have", true),
    )
    val everything = SupportedPrivilege(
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
    val onlyRead = SupportedPrivilege("all", "Everything", true, read)

    /** Every privilege here, and whether it is abstract. */
    private val byName: Map<String, Boolean> = buildMap {
        fun add(privilege: SupportedPrivilege) {
            put(privilege.name, privilege.isAbstract)
            privilege.parts.forEach { add(it) }
        }
        add(everything)
    }

    /** Null if there is no privilege called [name]. */
    fun isAbstract(name: String): Boolean? = byName[name]
}

/** The privilege that stands for this. */
internal val Access.privilege: String get() = if (this == Access.Read) "read" else "write"
