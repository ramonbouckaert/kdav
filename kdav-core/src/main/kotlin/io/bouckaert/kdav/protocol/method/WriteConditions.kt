package io.bouckaert.kdav.protocol.method

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.condition.checkPreconditions
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.storage.Resource

/**
 * Fails unless the user may write the content of [existing], which is at the target, and it meets the request's
 * conditions. If that is null, there is nothing yet, and the user must be allowed to add to [parent].
 */
internal fun Exchange.requireWritable(existing: Resource?, parent: Resource?) {
    if (existing == null) rights.require(target.parent, parent, Privilege.Bind)
    else rights.require(target, existing, Privilege.WriteContent)
    call.checkPreconditions(existing)
}
