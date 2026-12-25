package io.bouckaert.kdav.storage.metadata.snapshot

import java.time.Instant

/** What the name of a snapshot says about it. ZFS puts the name of the dataset and `@` in front of the [label]. */
internal class SnapshotName(
    val label: String,
    /** The time in the name, if kdav made it. */
    val time: String,
) {
    /** When kdav made it, or null if something else did. */
    val made: Instant? get() = SnapshotNames.parseTime(time)
}
