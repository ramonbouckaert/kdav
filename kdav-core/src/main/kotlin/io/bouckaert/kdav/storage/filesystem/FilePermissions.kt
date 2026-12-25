package io.bouckaert.kdav.storage.filesystem

import io.bouckaert.kdav.storage.Access
import io.bouckaert.kdav.storage.Grantee
import io.bouckaert.kdav.storage.Permissions
import java.nio.file.Path

/** Who may do what with files. The file system keeps that, and makes sure of it. */
internal interface FilePermissions {
    /** Whether the user has this [access] to [entry]. */
    fun allows(entry: Entry, access: Access): Boolean

    /** Everything that the user may do with [entry]. */
    fun access(entry: Entry): Set<Access> = Access.entries.filterTo(mutableSetOf()) { allows(entry, it) }

    /** Whether the user can add and remove members of [directory]. */
    fun canChange(directory: Path): Boolean

    /** Whether the user may change the permissions of [entry]. */
    fun isOwn(entry: Entry): Boolean

    /** Whether [entry] is in a directory like `/tmp`, where users can move and delete only what is their own. */
    fun isStuck(entry: Entry): Boolean

    /** Null if [entry] has just been deleted, or if there is no way to find out. */
    fun of(entry: Entry): Permissions?

    /** Replaces the permissions on [entry]. Whatever is later created in a directory gets the same. */
    fun replace(entry: Entry, permissions: Map<Grantee, Set<Access>>)

    /**
     * Lets everybody who can read the [file] execute it, or nobody. If it is that way already, whoever can execute it
     * stays the same.
     */
    fun setExecutable(file: Entry, isExecutable: Boolean)

    /** Undoes [setExecutable]: gives a file back the permissions that it had as this [file]. */
    fun restoreExecutable(file: Entry)
}
