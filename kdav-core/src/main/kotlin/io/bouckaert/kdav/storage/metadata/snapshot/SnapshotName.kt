package io.bouckaert.kdav.storage.metadata.snapshot

import java.time.Instant

/** What the name of a snapshot says about it. ZFS puts the name of the dataset and `@` in front of the [label]. */
internal class SnapshotName(
    val label: String,
    /** Whether kdav made it for a sync token. */
    val isForSync: Boolean,
    /** The time in the name, if kdav made it. */
    val time: String,
    /** The inode number of the only file that this has a version of, or null if it can have one of any file. */
    val inode: Long?,
    /** The earlier version that the file had been changed back to, if this was made because of that. */
    val restored: VersionId?,
) {
    /** When kdav made it, or null if something else did. */
    val made: Instant? get() = SnapshotNames.parseTime(time)
}
