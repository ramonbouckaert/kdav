package io.bouckaert.kdav.protocol.access.acl

import io.bouckaert.kdav.storage.Access
import io.bouckaert.kdav.storage.Grantee

/** Grants or denies [access] to [grantee] (RFC 3744 section 5.5). */
internal data class Ace(val grantee: Grantee, val isGrant: Boolean, val access: Set<Access>)
