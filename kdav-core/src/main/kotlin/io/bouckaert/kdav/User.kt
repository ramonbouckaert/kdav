package io.bouckaert.kdav

import io.bouckaert.kdav.storage.SystemUser

/** Someone who uses a WebDAV tree. */
public class User(
    /** Locks record who created them by this name. */
    public val name: String,
    /** The Linux user whose permissions apply to files, or null for the one that runs this process. */
    public val systemUser: SystemUser? = null,
    /** What the user may not do, even where the permissions on the files allow it. */
    public val denied: Set<Privilege> = emptySet(),
)

/** The Linux user whose permissions apply to files. */
internal val User.linuxUser: SystemUser get() = systemUser ?: SystemUser.process
