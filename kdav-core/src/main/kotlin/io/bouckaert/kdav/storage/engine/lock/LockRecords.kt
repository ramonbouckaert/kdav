package io.bouckaert.kdav.storage.engine.lock

import io.bouckaert.kdav.storage.Lock
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.metadata.Metadata
import io.bouckaert.kdav.storage.metadata.MetadataStore
import io.bouckaert.kdav.storage.metadata.Schema
import io.bouckaert.kdav.storage.metadata.record.RecordedLock
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.time.InstantSource

/** Reads and writes the locks that are recorded with files and directories. */
internal class LockRecords(
    private val files: ResourceFiles,
    private val metadata: MetadataStore,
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
    fun write(file: Path, locks: List<Lock>) =
        metadata.write(file, Schema.locks, locks.map { it.toRecord() }.ifEmpty { null })

    private fun RecordedLock.toLock(isRootCollection: Boolean, now: Instant): Lock {
        val remaining = Duration.between(now, expires)
        return Lock(token, root, isRootCollection, isExclusive, isInfinite, owner, creator, expires, remaining)
    }

    private fun Lock.toRecord() = RecordedLock(token, root, isExclusive, isInfinite, owner, creator, expires)
}
