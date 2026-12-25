package io.bouckaert.kdav.storage.engine.lock

import io.bouckaert.kdav.storage.Lock
import io.bouckaert.kdav.storage.LockedException
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.part.ResourceLocks
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.Identity
import io.bouckaert.kdav.storage.metadata.Metadata
import io.bouckaert.kdav.storage.metadata.MetadataStore
import io.bouckaert.kdav.storage.metadata.Schema

/** Works out from what is recorded which locks cover what. Requests are those of [user]. */
internal class RecordedLocks(
    private val files: ResourceFiles,
    private val metadata: MetadataStore,
    private val records: LockRecords,
    private val identity: Identity,
    private val user: String?,
) : ResourceLocks {
    override fun on(entry: Entry, inherited: List<Lock>): List<Lock> = on(entry, inherited, metadata.of(entry))

    override fun on(entry: Entry, inherited: List<Lock>, recorded: Metadata): List<Lock> {
        val direct = records.countingFor(entry, recorded)
        val onOtherPaths = onOtherPathsOf(entry, files.pathOf(entry), recorded)
        return (direct + inherited + onOtherPaths).distinctBy { it.token }
    }

    override fun at(entry: Entry): List<Lock> = records.of(entry).filter { it.root == files.pathOf(entry) }

    override fun inheritedBy(entry: Entry): List<Lock> =
        files.collectionsAbove(entry).flatMap { records.countingFor(it) }.filter { it.isInfinite }.toList()

    override fun onOtherPathsOf(entry: Entry, ignored: ResourcePath): List<Lock> =
        onOtherPathsOf(entry, ignored, metadata.of(entry))

    /**
     * Only recorded paths are known: ZFS cannot say where a file's hard links are. Other programs may have made them
     * out of date.
     */
    private fun onOtherPathsOf(entry: Entry, ignored: ResourcePath, recorded: Metadata): List<Lock> {
        if (!entry.isShared) return emptyList()
        return identity.asServer {
            recorded[Schema.bindings].orEmpty().filterNot { it.isWithin(ignored) }
                .mapNotNull { files.find(it) }
                .filter { it.isSameFile(entry) }
                .flatMap { inheritedBy(it) }
        }
    }

    override fun requireToken(entry: Entry, tokens: Set<String>) = requireToken(on(entry), files.pathOf(entry), tokens)

    override fun requireToken(locks: List<Lock>, path: ResourcePath, tokens: Set<String>) {
        if (locks.isNotEmpty() && locks.none { it.isUsable(tokens) }) {
            throw LockedException(locks.first(), path, isConflict = false)
        }
    }

    /** Only the creator of a lock can use its token (RFC 4918 section 6.4). */
    private fun Lock.isUsable(tokens: Set<String>) = token in tokens && creator == user
}
