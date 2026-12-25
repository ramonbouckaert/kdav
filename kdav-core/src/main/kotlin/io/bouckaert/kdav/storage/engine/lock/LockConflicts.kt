package io.bouckaert.kdav.storage.engine.lock

import io.bouckaert.kdav.storage.Lock
import io.bouckaert.kdav.storage.LockedException
import io.bouckaert.kdav.storage.ResourcePath

/** Fails if what is at [path] cannot have another lock besides the [existing] ones, which may be [isExclusive]. */
internal fun requireCompatible(existing: List<Lock>, isExclusive: Boolean, path: ResourcePath) {
    val conflict = existing.find { it.isExclusive || isExclusive } ?: return
    throw LockedException(conflict, path, isConflict = true)
}
