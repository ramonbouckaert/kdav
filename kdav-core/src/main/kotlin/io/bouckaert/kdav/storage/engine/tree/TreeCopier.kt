package io.bouckaert.kdav.storage.engine.tree

import io.bouckaert.kdav.storage.ResourceFailure
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.engine.file.AllowedPaths
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.operation.Coordinator
import io.bouckaert.kdav.storage.engine.operation.failureOf
import io.bouckaert.kdav.storage.engine.part.MemberOrdering
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.metadata.MetadataStore
import java.nio.file.Path

/** Makes hidden copies of files, and of directories with everything in them. */
internal class TreeCopier(
    private val files: ResourceFiles,
    private val paths: AllowedPaths,
    private val fileSystem: FileSystem,
    private val coordinator: Coordinator,
    private val metadata: MetadataStore,
    private val ordering: MemberOrdering,
    private val removal: Removal,
) {
    private class Progress {
        val failures = mutableListOf<ResourceFailure>()

        /** The copies of files that have several paths. */
        val copies = mutableMapOf<Pair<Long, Long>, Path>()
    }

    /**
     * Copies [source] to [target], with its members only if this is to [recurse]. Returns the members that cannot be
     * copied, by their paths in [from], or if the problem is with where they are going, in [to]. Throws if [source]
     * itself cannot be copied.
     */
    fun copy(
        source: Entry,
        from: ResourcePath,
        target: Path,
        to: ResourcePath,
        recurse: Boolean,
    ): List<ResourceFailure> = Progress().also { copyTree(source, from, target, to, recurse, it) }.failures

    private fun copyTree(
        source: Entry,
        from: ResourcePath,
        target: Path,
        to: ResourcePath,
        recurse: Boolean,
        progress: Progress,
    ) {
        if (!source.isDirectory) return copyFile(source, target, progress)
        // In order, because the age of a member can decide its place.
        val members = if (recurse) ordering.membersOf(source) else emptyList()
        fileSystem.createDirectory(target)
        metadata.copy(source.path, target)
        for (member in members) {
            val copy = target.resolve(member.name)
            val failure = fileSystem.failureOf {
                paths.requireReadable(member)
                copyTree(member, from / member.name, copy, to / member.name, true, progress)
            } ?: continue
            removal.discard(copy)
            val path = (if (failure.reason in destinationFaults) to else from) / member.name
            progress.failures += ResourceFailure(path, member.isDirectory, failure)
        }
    }

    /** A file with several paths in the source is copied once, and the copy has several too (RFC 5842 section 2.3). */
    private fun copyFile(source: Entry, target: Path, progress: Progress) {
        val copy = if (source.isShared) progress.copies[source.file] else null
        if (copy != null) return fileSystem.link(target, copy)
        coordinator.hold(source) {
            if (files.existing(source.path).isDirectory) throw StoreException(Reason.NotFound) // it has just become one
            fileSystem.openToRead(source.path).use { input ->
                fileSystem.create(target).use { fileSystem.clone(input, it) }
            }
            metadata.copy(source.path, target)
        }
        fileSystem.permissions.setExecutable(files.existing(target), source.isExecutable)
        if (source.isShared) progress.copies[source.file] = target
    }

    private companion object {
        /** Problems with where a copy is going, not with what is being copied. */
        val destinationFaults =
            setOf(Reason.QuotaExceeded, Reason.DiskFull, Reason.InsufficientStorage, Reason.NameTooLong)
    }
}
