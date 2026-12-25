package io.bouckaert.kdav.storage.engine.version

import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.metadata.Metadata
import io.bouckaert.kdav.storage.metadata.snapshot.Snapshot

/** A file as it was in a [snapshot]. */
internal class SavedState(
    val snapshot: Snapshot,
    val entry: Entry,
    /** Only what belongs to a version. */
    val metadata: Metadata,
) {
    val fingerprint: String = fingerprint(entry, metadata)
}
