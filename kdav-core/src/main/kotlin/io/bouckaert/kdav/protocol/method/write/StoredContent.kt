package io.bouckaert.kdav.protocol.method.write

import io.bouckaert.kdav.protocol.condition.lockTokens
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.conflict
import io.bouckaert.kdav.protocol.failure.forbidden
import io.bouckaert.kdav.protocol.method.methodNotAllowed
import io.bouckaert.kdav.protocol.method.requireWritable
import io.bouckaert.kdav.protocol.ordering.position
import io.bouckaert.kdav.storage.PutResult
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.Upload

/** Stores the [upload] at the target, where there is [existing] now, or nothing if that is null. */
internal suspend fun Exchange.storeContent(existing: Resource?, upload: Upload): PutResult {
    if (existing?.isCollection == true) methodNotAllowed(existing)
    if (target.hasTrailingSlash) conflict()
    val parent = store.find(target.path.parent)

    // Checked again when the upload is complete. Checking now saves a pointless upload.
    val check = { resource: Resource? ->
        if (resource?.redirect != null) forbidden() // RFC 4437 section 5
        requireWritable(resource, parent)
    }
    check(existing)
    return store.put(target.path, upload, call.lockTokens, position(target.parent), check)
}
