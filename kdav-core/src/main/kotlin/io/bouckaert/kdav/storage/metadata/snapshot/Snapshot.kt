package io.bouckaert.kdav.storage.metadata.snapshot

import io.bouckaert.kdav.storage.filesystem.Dataset
import java.nio.file.Path

/** Everything on a [dataset], as it was when this was made. */
internal class Snapshot(val dataset: Dataset, val name: SnapshotName) {
    /** Where to find what was at the path [current] in the dataset. */
    fun path(current: Path): Path =
        dataset.snapshots.resolve(name.label).resolve(dataset.mountPoint.relativize(current))
}
