package io.bouckaert.kdav.storage.engine.lock

import io.bouckaert.kdav.storage.Lock
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.Identity
import io.bouckaert.kdav.storage.metadata.Metadata
import io.bouckaert.kdav.storage.metadata.MetadataStore
import io.bouckaert.kdav.storage.metadata.Schema

/** Finds the locks that resources have because of the collections that they are in. */
internal class InheritedLocks(
    private val files: ResourceFiles,
    private val metadata: MetadataStore,
    private val records: LockRecords,
    private val identity: Identity,
) {
    fun of(entry: Entry): List<Lock> =
        files.collectionsAbove(entry).flatMap { records.countingFor(it) }.filter { it.isInfinite }.toList()

    /**
     * The locks on the collections that [entry] is in by way of its other paths, except those within [ignored].
     * Only recorded paths are known: ZFS cannot say where a file's hard links are. Other programs may have made them
     * out of date.
     */
    fun onOtherPathsOf(
        entry: Entry,
        ignored: ResourcePath = files.pathOf(entry),
        recorded: Metadata = metadata.of(entry),
    ): List<Lock> {
        if (!entry.isShared) return emptyList()
        return identity.asServer {
            recorded[Schema.bindings].orEmpty().filterNot { it.isWithin(ignored) }
                .mapNotNull { files.find(it) }
                .filter { it.isSameFile(entry) }
                .flatMap { of(it) }
        }
    }
}
