package io.bouckaert.kdav.storage.engine.lock

import io.bouckaert.kdav.storage.Lock
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.operation.Coordinator
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.metadata.Metadata
import io.bouckaert.kdav.storage.metadata.MetadataStore
import io.bouckaert.kdav.storage.metadata.Schema
import io.bouckaert.kdav.storage.metadata.record.RecordedLock
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.time.InstantSource

/** Reads and writes what is recorded with files and directories for locks: these themselves, and paths of the files. */
internal class LockRecords(
    private val files: ResourceFiles,
    private val metadata: MetadataStore,
    private val coordinator: Coordinator,
    private val clock: InstantSource,
) {
    /**
     * The locks stored with [entry] that have not expired. They may no longer count. If they are damaged there is no
     * telling who held them, so there are none, which lets the file be used again.
     */
    fun of(entry: Entry, recorded: Metadata = metadata.of(entry)): List<Lock> {
        val now = clock.instant()
        return recorded[Schema.locks].orEmpty().filter { it.expires > now }.map { it.toLock(entry.isDirectory, now) }
    }

    /**
     * The locks taken out on [entry] itself. A lock counts only while its root still leads to the same
     * file, so one that was copied or renamed by another program is ignored.
     */
    fun countingFor(entry: Entry, recorded: Metadata = metadata.of(entry)): List<Lock> =
        of(entry, recorded).filter { it.root == files.pathOf(entry) || files.leadsTo(it.root, entry) }

    /** Stores [locks] with [file] in place of those that it has. */
    fun write(file: Path, locks: List<Lock>) = writeRecords(file, locks.map { it.toRecord() })

    /** Restarts the lock on [entry] that has this [token] with a new [timeout], or removes it if that is null. */
    fun update(entry: Entry, token: String, timeout: Duration?) {
        val expires = timeout?.let { clock.instant() + it }
        val updated = countingFor(entry).map { it.toRecord() }
            .mapNotNull { if (it.token == token) expires?.let { time -> it.copy(expires = time) } else it }
        writeRecords(entry.path, updated)
    }

    private fun writeRecords(file: Path, locks: List<RecordedLock>) =
        metadata.write(file, Schema.locks, locks.ifEmpty { null })

    /**
     * Records that [file] is at [path], or is about to be. That lets a lock on a collection which [path] is in
     * protect the file everywhere, so it has to be done for every file with several paths that is in one.
     */
    fun addPath(file: Entry, path: ResourcePath): Unit = coordinator.record {
        val recorded = metadata.of(file)[Schema.bindings].orEmpty()
        if (path in recorded) return
        val all = recorded + path
        val paths = if (Schema.bindings.hasRoomFor(all)) all else recorded.filter { files.leadsTo(it, file) } + path
        metadata.write(file.path, Schema.bindings, paths)
    }

    private fun RecordedLock.toLock(isRootCollection: Boolean, now: Instant): Lock {
        val remaining = Duration.between(now, expires)
        return Lock(token, root, isRootCollection, isExclusive, isInfinite, owner, creator, expires, remaining)
    }

    private fun Lock.toRecord() = RecordedLock(token, root, isExclusive, isInfinite, owner, creator, expires)
}
