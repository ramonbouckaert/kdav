package io.bouckaert.kdav.storage.engine.part

import io.bouckaert.kdav.storage.Sync
import java.nio.file.Path

/** Knows the states of collections (RFC 6578). */
internal interface SyncStates {
    /** Null if there is no way to find out about changes in [directory]. */
    fun of(directory: Path): Sync?
}
