package io.bouckaert.kdav.protocol.method

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.condition.checkPreconditions
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason

/**
 * Fails unless the user may write the content of [existing], which is at the target, and it meets the request's
 * conditions. If that is null, there is nothing yet, and the user must be allowed to add to [parent].
 */
internal fun Exchange.requireWritable(existing: Resource?, parent: Resource?) {
    if (existing == null) {
        rights.require(target.parent, parent, Privilege.Bind)
        requireParent(parent)
    } else {
        rights.require(target, existing, Privilege.WriteContent)
    }
    call.checkPreconditions(existing)
}

/**
 * Fails unless [parent] can have members. That has to be checked before any conditions, which do not matter if the
 * request could not work anyway (RFC 9110 section 13.2.1).
 */
internal fun requireParent(parent: Resource?) {
    if (parent?.isCollection != true) throw StoreException(Reason.ParentNotFound)
}
