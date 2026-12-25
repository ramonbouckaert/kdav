package io.bouckaert.kdav.storage.metadata.snapshot

import java.time.Instant

/**
 * What the name of a snapshot that kdav made says about it. ZFS puts the name of the dataset and `@` in front of the
 * [label].
 */
internal class SnapshotName(
    val label: String,
    /** When it was made, as it is in the name. */
    val time: String,
    val made: Instant,
)
