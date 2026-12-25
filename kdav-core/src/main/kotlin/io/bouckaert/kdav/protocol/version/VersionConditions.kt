package io.bouckaert.kdav.protocol.version

import io.bouckaert.kdav.protocol.failure.conflict
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason

/** Fails with [condition] if [block] could not keep a version. */
internal inline fun <T> withVersionKept(condition: String, block: () -> T): T = try {
    block()
} catch (e: StoreException) {
    if (e.reason != Reason.VersionNotKept) throw e
    conflict(condition)
}
