package io.bouckaert.kdav.storage.engine.tree

import io.bouckaert.kdav.storage.engine.operation.Affected
import io.bouckaert.kdav.storage.filesystem.Entry
import java.nio.file.Path

/** What has to happen for a copy to take effect at [target], which is in [parent]. */
internal class CopyPlan(val target: Path, val parent: Entry) : Affected {
    /** Copies, and what is already there of the same kind. */
    val updated = mutableListOf<Pair<Entry, Entry>>()
    val removed = mutableListOf<Path>()

    /** Copies, and where they go. */
    val added = mutableListOf<Pair<Entry, Path>>()
    override val entries = mutableListOf(parent)

    /** Whether what is at [target] has to go, because it is not of the same kind as the copy. */
    val isReplacement: Boolean get() = target in removed
}
