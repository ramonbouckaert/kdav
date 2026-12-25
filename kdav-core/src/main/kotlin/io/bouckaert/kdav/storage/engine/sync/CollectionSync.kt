package io.bouckaert.kdav.storage.engine.sync

import io.bouckaert.kdav.storage.Sync
import io.bouckaert.kdav.storage.filesystem.Dataset
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileTree
import io.bouckaert.kdav.storage.metadata.snapshot.Snapshot
import io.bouckaert.kdav.storage.metadata.snapshot.SnapshotStore
import java.nio.file.FileSystemException
import java.nio.file.NoSuchFileException
import java.nio.file.Path

/** Finds out what has changed in [directory], which is on [dataset], by comparing snapshots. */
internal class CollectionSync(
    private val tree: FileTree,
    private val snapshots: SnapshotStore,
    private val dataset: Dataset,
    private val directory: Path,
    private val comparison: Comparison,
) : Sync {
    override val token: String get() = tokenFor(presentState()).toString()

    override fun isCurrent(token: String): Boolean {
        val known = SyncToken.parse(token)?.takeIf { it.progress == null }?.let { snapshotFor(it) }
        return known != null && isUnchangedSince(known)
    }

    /**
     * What has changed since [token], or without one, everything. Null if the token is for something else, or for a
     * snapshot that is gone.
     */
    fun changes(token: String?, recurse: Boolean, limit: Int): Differences? {
        if (token == null) return compare(null, presentState(), recurse, limit)
        val known = SyncToken.parse(token) ?: return null
        val snapshot = snapshotFor(known) ?: return null
        val progress = known.progress ?: return compare(snapshot, presentState(), recurse, limit)
        // The client has a part of the changes between two snapshots, and gets the rest of those before any others.
        val base = progress.base?.let { snapshots.find(dataset, it) ?: return null }
        return compare(base, snapshot, recurse, limit, progress.last)
    }

    private fun compare(
        old: Snapshot?,
        new: Snapshot,
        recurse: Boolean,
        limit: Int,
        after: List<String>? = null,
    ): Differences? {
        val all = if (old?.name?.time == new.name.time) emptySequence() else
            comparison.differences(old?.path(directory), new.path(directory), recurse, after)
        val found = all.take(if (limit == Int.MAX_VALUE) limit else limit + 1).toList()
        // If one was destroyed in the meantime, that looked as if everything in it had been deleted.
        if (old != null && !snapshots.exists(old) || !snapshots.exists(new)) return null
        val reported = found.take(limit)
        if (reported.size < found.size) {
            val progress = SyncToken.Progress(old?.name?.time, reported.last().path)
            return Differences(reported, tokenFor(new, progress), isComplete = false)
        }
        return Differences(reported, tokenFor(new), isComplete = after == null || isUnchangedSince(new))
    }

    /** A snapshot that has everything in the directory as it is now. */
    private fun presentState(): Snapshot =
        snapshots.latest(dataset)?.takeIf { isUnchangedSince(it) } ?: snapshots.create(dataset)

    private fun isUnchangedSince(snapshot: Snapshot): Boolean {
        val old = directoryIn(snapshot)?.takeIf { it.isDirectory } ?: return false
        return comparison.differences(old.path, directory, recurse = true).none()
    }

    private fun tokenFor(snapshot: Snapshot, progress: SyncToken.Progress? = null): SyncToken {
        val old = directoryIn(snapshot) ?: throw NoSuchFileException(snapshot.path(directory).toString())
        return SyncToken(snapshot.name.time, old.inode, progress)
    }

    /** The snapshot that [token] stands for, or null if it is gone or the token was made for something else. */
    private fun snapshotFor(token: SyncToken): Snapshot? =
        snapshots.find(dataset, token.snapshot)?.takeIf { directoryIn(it)?.inode == token.collection }

    /**
     * What the directory was in the [snapshot], or null if it was not there. Its inode number is not always the present
     * one: the top directory of a dataset has another number in every snapshot.
     */
    private fun directoryIn(snapshot: Snapshot): Entry? = try {
        tree.entry(snapshot.path(directory))
    } catch (_: FileSystemException) {
        null
    }

    /** The [differences] from what a client knew. After applying them, it knows the state that [token] stands for. */
    class Differences(val differences: List<Comparison.Difference>, val token: SyncToken, val isComplete: Boolean)
}
