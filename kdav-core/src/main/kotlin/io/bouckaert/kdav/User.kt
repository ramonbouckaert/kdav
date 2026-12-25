package io.bouckaert.kdav

import io.bouckaert.kdav.storage.Access
import io.bouckaert.kdav.storage.Resource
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

/**
 * Kinds of access, from RFC 3744 section 3. Its `DAV:write` is [WriteContent], [WriteProperties], [Bind] and [Unbind].
 * [WriteAcl] is to change permissions.
 */
public enum class Privilege(internal val label: String) {
    Read("read"),
    WriteContent("write-content"),
    WriteProperties("write-properties"),
    Bind("bind"),
    Unbind("unbind"),
    WriteAcl("write-acl"),
}

/** Whether the user, who may be nobody in particular, has [privilege] for [resource]. */
internal fun User?.has(privilege: Privilege, resource: Resource): Boolean = !isDenied(privilege) && when (privilege) {
    Privilege.Read -> Access.Read in resource.access
    Privilege.WriteContent, Privilege.WriteProperties -> Access.Write in resource.access
    // These mean nothing for anything else (RFC 3744 sections 3.9 and 3.10).
    Privilege.Bind, Privilege.Unbind -> !resource.isCollection || Access.Write in resource.access
    Privilege.WriteAcl -> resource.canChangePermissions
}

internal fun User?.isDenied(privilege: Privilege): Boolean = this != null && privilege in denied
