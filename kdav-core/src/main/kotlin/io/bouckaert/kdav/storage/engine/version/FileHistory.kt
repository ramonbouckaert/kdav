package io.bouckaert.kdav.storage.engine.version

import io.bouckaert.kdav.storage.metadata.snapshot.VersionId

/**
 * The versions of one file, worked out from the [states] of it that snapshots have. A version lasts for as long as
 * snapshots show no change to the content or dead properties. It then has a successor, unless the snapshot says that
 * the change was to go back to an earlier version.
 */
internal class FileHistory(states: List<SavedState>) {
    /** From old to new. */
    val versions: List<SavedVersion>

    /** The version that the file was in the newest snapshot. */
    val latest: SavedVersion

    private val latestFingerprint: String

    init {
        require(states.isNotEmpty())
        /** What the file was, one after the other. An earlier version can come up again. */
        val steps = mutableListOf<SavedVersion>()
        for (run in runs(states.sortedWith(byAge))) {
            val restored = run.firstNotNullOfOrNull { state -> steps.find { it.id == state.snapshot.name.restored } }
            steps += restored ?: SavedVersion(newId(run.first(), steps), run.first(), steps.lastOrNull())
        }
        versions = steps.distinct()
        latest = steps.last()
        latestFingerprint = states.maxBy { it.entry.changed }.fingerprint
    }

    /** Whether a file with this [fingerprint] is still the [latest] version. */
    fun isLatest(fingerprint: String): Boolean = fingerprint == latestFingerprint

    fun successorsOf(version: SavedVersion): List<SavedVersion> = versions.filter { it.predecessor === version }

    /**
     * The clock says which came first, so no command has to be run. Snapshots themselves have no usable time. kdav
     * makes none while a file stays the same, so its own, which has an inode number, is the oldest. The names of others
     * often have the time in them.
     */
    private val byAge
        get() = compareBy<SavedState>(
            { it.entry.changed },
            { it.snapshot.name.inode == null },
            { it.snapshot.name.label },
        )

    /** Groups states that follow each other without a change. */
    private fun runs(states: List<SavedState>): List<List<SavedState>> {
        val runs = mutableListOf<MutableList<SavedState>>()
        for (state in states) {
            if (runs.lastOrNull()?.last()?.fingerprint == state.fingerprint) runs.last() += state
            else runs += mutableListOf(state)
        }
        return runs
    }

    /** It does not depend on the snapshot, because another one can have the same version for longer. */
    private fun newId(state: SavedState, existing: List<SavedVersion>): VersionId {
        val id = VersionId(state.entry.inode, state.fingerprint)
        if (existing.none { it.id == id }) return id
        // Dead properties were changed and then changed back, with a version in between.
        return VersionId(id.inode, hash { writeUTF(id.hash); writeTime(state.entry.changed) })
    }
}
