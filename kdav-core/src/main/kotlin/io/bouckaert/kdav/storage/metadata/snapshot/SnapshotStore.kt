package io.bouckaert.kdav.storage.metadata.snapshot

import io.bouckaert.kdav.storage.filesystem.Dataset
import java.nio.file.Path

/** Snapshots, which show how files were earlier. kdav makes them for sync tokens and for versions. */
internal interface SnapshotStore {
    /** The dataset that has [directory], or null if there cannot be snapshots of it. */
    fun datasetOf(directory: Path): Dataset?

    fun exists(snapshot: Snapshot): Boolean

    /** Makes a snapshot for a sync token. */
    fun createForSync(dataset: Dataset): Snapshot

    /** The snapshot for a sync token that was made at this [time], or null if it is gone. */
    fun findForSync(dataset: Dataset, time: String): Snapshot?

    /** The newest snapshot for a sync token. */
    fun latestForSync(dataset: Dataset): Snapshot?

    /** Makes a snapshot for a version of the file with this [inode]. It can be an earlier version, [restored]. */
    fun createForVersion(dataset: Dataset, inode: Long, restored: VersionId? = null): Snapshot

    /** The snapshots that can have a version of the file with this [inode]. */
    fun withVersionsOf(dataset: Dataset, inode: Long): List<Snapshot>

    /** Destroys the snapshots of the datasets in [directory], and of the one that it is on, that are too old. */
    fun destroyExpired(directory: Path)
}
