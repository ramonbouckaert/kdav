package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.storage.Sync
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Finds out what has changed in [directory], which is on [dataset], by comparing snapshots. */
internal class CollectionSync(
    private val snapshots: Snapshots,
    private val dataset: Snapshots.Dataset,
    private val directory: Path,
    private val comparison: Comparison,
) : Sync {
    /** The [differences] from what the client knew. After applying them, it knows the state that [token] stands for. */
    class Result(val differences: List<Difference>, val token: SyncToken, val isComplete: Boolean)

    override val token: String get() = tokenFor(presentState()).toString()

    override fun isCurrent(token: String): Boolean {
        val known = SyncToken.parse(token)?.takeIf { it.progress == null }?.let { snapshotFor(it) }
        return known != null && isUnchangedSince(known)
    }

    /**
     * What has changed since [token], or without one, everything. Null if the token is for something else, or for a
     * snapshot that is gone.
     */
    fun changes(token: String?, recurse: Boolean, limit: Int): Result? {
        if (token == null) return compare(null, presentState(), recurse, limit)
        val known = SyncToken.parse(token) ?: return null
        val snapshot = snapshotFor(known) ?: return null
        val progress = known.progress ?: return compare(snapshot, presentState(), recurse, limit)
        // The client has a part of the changes between two snapshots, and gets the rest of those before any others.
        val base = progress.base?.let { snapshots.find(dataset, it) ?: return null }
        return compare(base, snapshot, recurse, limit, progress.last)
    }

    private fun compare(
        old: Snapshots.Snapshot?,
        new: Snapshots.Snapshot,
        recurse: Boolean,
        limit: Int,
        after: List<String>? = null,
    ): Result? {
        val all = if (old?.time == new.time) emptySequence() else
            comparison.differences(old?.path(directory), new.path(directory), recurse, after)
        val found = all.take(if (limit == Int.MAX_VALUE) limit else limit + 1).toList()
        // If one was destroyed in the meantime, that looked as if everything in it had been deleted.
        if (old?.exists() == false || !new.exists()) return null
        val reported = found.take(limit)
        if (reported.size < found.size) {
            val progress = SyncToken.Progress(old?.time, reported.last().path)
            return Result(reported, tokenFor(new, progress), isComplete = false)
        }
        return Result(reported, tokenFor(new), isComplete = after == null || isUnchangedSince(new))
    }

    /** A snapshot that has everything in the directory as it is now. */
    private fun presentState(): Snapshots.Snapshot =
        snapshots.latest(dataset)?.takeIf { isUnchangedSince(it) } ?: snapshots.create(dataset)

    private fun isUnchangedSince(snapshot: Snapshots.Snapshot): Boolean {
        val old = snapshot.path(directory)
        return Files.isDirectory(old, NOFOLLOW_LINKS) && comparison.differences(old, directory, recurse = true).none()
    }

    private fun tokenFor(snapshot: Snapshots.Snapshot, progress: SyncToken.Progress? = null) =
        SyncToken(snapshot.time, inodeIn(snapshot), progress)

    /** The snapshot that [token] stands for, or null if it is gone or the token was made for something else. */
    private fun snapshotFor(token: SyncToken): Snapshots.Snapshot? = snapshots.find(dataset, token.snapshot)?.takeIf {
        try {
            inodeIn(it) == token.collection
        } catch (_: IOException) {
            false // the directory was not there
        }
    }

    /** Not always the present one: the top directory of a dataset has another number in every snapshot. */
    private fun inodeIn(snapshot: Snapshots.Snapshot): Long =
        Files.getAttribute(snapshot.path(directory), "unix:ino", NOFOLLOW_LINKS) as Long
}
