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
    /**
     * If this is not null, the user may do nothing with a resource unless this matches all of its path, even where the
     * permissions on the files allow it. What counts to add or remove something is the path of that, and not of the
     * collection that it is in.
     *
     * A path is decoded, has names as they are stored, and starts with a slash, which is all there is for the root of
     * the store. That of a collection ends with one too, like `/photos/2026/`. Names can have line breaks in them,
     * which `.` matches only with [RegexOption.DOT_MATCHES_ALL].
     */
    public val paths: Regex? = null,
)

/** The Linux user whose permissions apply to files. */
internal val User.linuxUser: SystemUser get() = systemUser ?: SystemUser.process
