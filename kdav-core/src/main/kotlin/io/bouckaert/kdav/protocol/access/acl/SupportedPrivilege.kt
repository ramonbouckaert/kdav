package io.bouckaert.kdav.protocol.access.acl

/** An abstract privilege is one that cannot be granted by itself (RFC 3744 section 5.3). */
internal class SupportedPrivilege(
    val name: String,
    val description: String,
    val isAbstract: Boolean,
    vararg val parts: SupportedPrivilege,
)
