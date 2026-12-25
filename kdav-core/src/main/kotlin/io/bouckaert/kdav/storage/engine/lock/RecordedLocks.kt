package io.bouckaert.kdav.storage.engine.lock

import io.bouckaert.kdav.storage.Lock
import io.bouckaert.kdav.storage.LockedException
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.part.ResourceLocks
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.metadata.Metadata
import io.bouckaert.kdav.storage.metadata.MetadataStore

/** Works out from what is recorded which locks cover what. Requests are those of [user]. */
internal class RecordedLocks(
    private val files: ResourceFiles,
    private val metadata: MetadataStore,
    private val records: LockRecords,
    private val inheritedLocks: InheritedLocks,
    private val user: String?,
) : ResourceLocks {
    override fun on(entry: Entry, inherited: List<Lock>): List<Lock> = on(entry, inherited, metadata.of(entry))

    override fun on(entry: Entry, inherited: List<Lock>, recorded: Metadata): List<Lock> {
        val direct = records.countingFor(entry, recorded)
        val onOtherPaths = inheritedLocks.onOtherPathsOf(entry, recorded = recorded)
        return (direct + inherited + onOtherPaths).distinctBy { it.token }
    }

    override fun at(entry: Entry): List<Lock> = records.of(entry).filter { it.root == files.pathOf(entry) }

    override fun inheritedBy(entry: Entry): List<Lock> = inheritedLocks.of(entry)

    override fun requireToken(entry: Entry, tokens: Set<String>) = requireToken(on(entry), files.pathOf(entry), tokens)

    override fun requireToken(locks: List<Lock>, path: ResourcePath, tokens: Set<String>) {
        if (locks.isNotEmpty() && locks.none { it.isUsable(tokens) }) {
            throw LockedException(locks.first(), path, isConflict = false)
        }
    }

    /** Only the creator of a lock can use its token (RFC 4918 section 6.4). */
    private fun Lock.isUsable(tokens: Set<String>) = token in tokens && creator == user
}
