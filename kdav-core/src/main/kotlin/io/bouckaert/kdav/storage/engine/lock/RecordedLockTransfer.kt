package io.bouckaert.kdav.storage.engine.lock

import io.bouckaert.kdav.storage.Lock
import io.bouckaert.kdav.storage.LockedException
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.part.LockTransfer
import io.bouckaert.kdav.storage.engine.part.ResourceLocks
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileTree
import io.bouckaert.kdav.storage.metadata.Metadata
import io.bouckaert.kdav.storage.metadata.MetadataStore
import io.bouckaert.kdav.storage.metadata.Schema
import java.io.IOException
import java.nio.file.FileSystemException
import java.nio.file.Path

/** Changes what is recorded about locks along with the paths of files. */
internal class RecordedLockTransfer(
    private val files: ResourceFiles,
    private val tree: FileTree,
    private val metadata: MetadataStore,
    private val records: LockRecords,
    private val bindings: BindingRecords,
    private val inheritedLocks: InheritedLocks,
    private val locks: ResourceLocks,
) : LockTransfer {
    override fun prepareMove(source: Entry, target: Path, collection: Entry, replaced: Entry?) {
        val inherited = locks.passedOnBy(collection)
        val kept = replaced?.let { locks.at(it) }.orEmpty()
        extend(source, files.pathOf(target), inherited, kept)
        // Locks count only at their own root, so these take effect as part of the rename.
        if (kept.isNotEmpty()) records.write(source.path, records.countingFor(source) + kept)
    }

    /**
     * Prepares [source] to become [path], where [inherited] locks cover the collection. That fails if they conflict
     * with locks that files in the source have because of their other paths. The locks [atPath] are for it alone.
     */
    private fun extend(source: Entry, path: ResourcePath, inherited: List<Lock>, atPath: List<Lock>) {
        if (inherited.isEmpty() && atPath.isEmpty()) return
        val from = files.pathOf(source)
        val shared = listOf(source).filterTo(mutableListOf()) { it.isShared }
        files.forEachWithin(source) { if (it.isShared) shared += it }
        for (file in shared) {
            val isSource = file === source
            val remaining = records.countingFor(file).filterNot { it.root.isWithin(from) } +
                inheritedLocks.onOtherPathsOf(file, ignored = from)
            requireCompatible(remaining, if (isSource) inherited + atPath else inherited, files.pathOf(file))
            if (inherited.isNotEmpty()) bindings.add(file, files.pathOf(file).moved(from, path))
        }
    }

    /** Fails if something that has the locks [existing] cannot also have the locks [added]. */
    private fun requireCompatible(existing: List<Lock>, added: List<Lock>, path: ResourcePath) {
        for (lock in added) {
            val conflict = existing.find { it.token != lock.token && (it.isExclusive || lock.isExclusive) } ?: continue
            throw LockedException(conflict, path, isConflict = true)
        }
    }

    override fun prepareBinding(source: Entry, target: Path, collection: Entry, replaced: Entry?) {
        val from = files.pathOf(source)
        val to = files.pathOf(target)
        val inherited = locks.passedOnBy(collection)
        val kept = replaced?.let { locks.at(it) }.orEmpty()
        requireCompatible(locks.on(source), inherited + kept, from)
        if (locks.inheritedBy(source).isNotEmpty()) bindings.add(source, from)
        if (inherited.isNotEmpty()) bindings.add(source, to)
        // Any old locks at the new path must not come back.
        val hasOldLocks = records.of(source).any { it.root == to }
        if (hasOldLocks || kept.isNotEmpty()) records.write(source.path, records.countingFor(source) + kept)
    }

    override fun handOver(locks: List<Lock>, file: Path) {
        // Locks count only at their own root, so these take effect as part of the rename.
        if (locks.isNotEmpty()) records.write(file, locks)
    }

    override fun unlinking(entry: Entry, unlink: () -> Unit) {
        val recorded = if (entry.isShared) metadata.of(entry) else Metadata(emptyMap())
        val remaining = records.countingFor(entry, recorded).filter { it.root != files.pathOf(entry) }
        if (records.of(entry, recorded).size == remaining.size) return unlink()
        forget(entry.path, remaining)
        try {
            unlink()
        } catch (e: IOException) {
            metadata.restore(entry.path, Schema.locks, recorded)
            throw e
        }
    }

    override fun forget(paths: List<Path>) {
        for (path in paths) tree.entry(path)?.let { forget(path, records.countingFor(it)) }
    }

    private fun forget(path: Path, remaining: List<Lock>) {
        try {
            records.write(path, remaining)
        } catch (_: FileSystemException) {
            // The user may not change the file. The other locks do not count where they are now.
        }
    }
}
