package io.bouckaert.kdav

import io.bouckaert.kdav.storage.SystemUser

/** Someone who uses a WebDAV tree. */
public class User(
    /** Locks record who created them by this name. */
    public val name: String,
    /** The Linux user whose permissions apply to files, or null for the one that runs this process. */
    public val systemUser: SystemUser? = null,
    /**
     * All that the user may do, as far as the permissions on the files allow it too. Each rule adds something. If this
     * is null, only those permissions count.
     */
    public val allowed: List<AccessRule>? = null,
)

/** The Linux user whose permissions apply to files. */
internal val User.linuxUser: SystemUser get() = systemUser ?: SystemUser.process
