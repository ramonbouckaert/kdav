package io.bouckaert.kdav.protocol.access.privilege

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.url.Target
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.StoreException

/** What the user who sent a request may do. RFC 3744 appendix B says which privileges a method needs. */
internal interface Rights {
    /**
     * Fails unless the user has all of [privileges] for the [target]. If there is nothing there, only the restrictions
     * on the user apply.
     */
    suspend fun require(target: Target, vararg privileges: Privilege)

    /** The same for the [resource] that is known to be at the [target], or null if there is nothing. */
    fun require(target: Target, resource: Resource?, vararg privileges: Privilege)

    /** Fails if the user may never use one of [privileges], whether or not there is anything at the [target]. */
    fun requireNotDenied(target: Target, vararg privileges: Privilege)

    /** Says that if Linux refuses what the request does next, that can only be for want of this [privilege]. */
    fun expect(target: Target, privilege: Privilege)

    /**
     * What to report if Linux does not permit something although the user has the privileges for it. Other things
     * matter to it too, such as whose files are in a directory like `/tmp`.
     */
    fun missing(refusal: StoreException): List<MissingPrivilege>
}
