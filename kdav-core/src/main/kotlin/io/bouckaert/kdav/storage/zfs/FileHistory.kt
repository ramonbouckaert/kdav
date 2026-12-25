package io.bouckaert.kdav.storage.zfs

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.attribute.FileTime
import java.security.MessageDigest

/**
 * Identifies a version of a file for all time. The [inode] number of the file is a part of it, so that snapshots made
 * for other files need not be looked at.
 */
internal data class VersionId(val inode: Long, val hash: String) {
    override fun toString(): String = "${inode.toString(16)}-$hash"

    companion object {
        private val syntax = Regex("([0-9a-f]{1,15})-([0-9a-f]{32})")

        /** Null if [text] cannot be the ID of a version. */
        fun parse(text: String): VersionId? =
            syntax.matchEntire(text)?.destructured?.let { (inode, hash) -> VersionId(inode.toLong(16), hash) }
    }
}

/** A file as it was in a [snapshot]. */
internal class SavedState(
    val snapshot: Snapshots.Snapshot,
    val entry: Entry,
    /** The attributes that belong to a version. */
    val attributes: Map<String, ByteArray>,
) {
    val fingerprint: String = fingerprint(entry, attributes)
}

internal class SavedVersion(val id: VersionId, val state: SavedState, val predecessor: SavedVersion?)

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
            val restored = run.firstNotNullOfOrNull { state -> steps.find { it.id == state.snapshot.restored } }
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
        get() = compareBy<SavedState>({ it.entry.changed }, { it.snapshot.inode == null }, { it.snapshot.label })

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

/** The same for two states of a file only if their content and [attributes] are the same. */
internal fun fingerprint(entry: Entry, attributes: Map<String, ByteArray>): String = hash {
    writeLong(entry.inode)
    writeTime(entry.created) // ZFS can use an inode number again
    writeLong(entry.size)
    writeTime(entry.modified)
    for ((name, value) in attributes.toSortedMap()) {
        writeUTF(name)
        writeInt(value.size)
        write(value)
    }
}

private fun DataOutputStream.writeTime(time: FileTime) = time.toInstant().let {
    writeLong(it.epochSecond)
    writeInt(it.nano)
}

private fun hash(write: DataOutputStream.() -> Unit): String {
    val content = ByteArrayOutputStream()
    DataOutputStream(content).write()
    return MessageDigest.getInstance("SHA-256").digest(content.toByteArray()).toHexString().take(32)
}
