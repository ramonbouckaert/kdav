package io.bouckaert.kdav.storage.filesystem

import java.nio.file.Path

/** The name of the directory where ZFS shows the snapshots of a dataset. */
internal const val SNAPSHOT_DIRECTORY = ".zfs"

/** A dataset whose top directory is at [mountPoint]. */
internal class Dataset(val name: String, val mountPoint: Path) {
    /** ZFS shows every snapshot in here. */
    val snapshots: Path = mountPoint.resolve(SNAPSHOT_DIRECTORY).resolve("snapshot")
}
