package io.bouckaert.kdav.storage.metadata.snapshot

import io.bouckaert.kdav.storage.filesystem.Dataset
import java.nio.file.Path

/** Snapshots, which show how files were earlier. kdav makes them for sync tokens. */
internal interface SnapshotStore {
    /** The dataset that has [directory], or null if there cannot be snapshots of it. */
    fun datasetOf(directory: Path): Dataset?

    fun exists(snapshot: Snapshot): Boolean

    fun create(dataset: Dataset): Snapshot

    /** The snapshot that was made at this [time], or null if it is gone. */
    fun find(dataset: Dataset, time: String): Snapshot?

    /** The newest one that kdav made. */
    fun latest(dataset: Dataset): Snapshot?

    /** Destroys the snapshots of the datasets in [directory], and of the one that it is on, that are too old. */
    fun destroyExpired(directory: Path)
}
