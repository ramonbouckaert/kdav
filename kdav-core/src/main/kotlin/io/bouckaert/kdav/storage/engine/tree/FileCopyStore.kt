package io.bouckaert.kdav.storage.engine.tree

import io.bouckaert.kdav.storage.CopyStore
import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.TransferResult
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.operation.Session
import io.bouckaert.kdav.storage.engine.operation.requestedAs
import io.bouckaert.kdav.storage.engine.part.FileVersions
import io.bouckaert.kdav.storage.engine.part.HiddenPlaces
import io.bouckaert.kdav.storage.engine.part.MemberOrdering
import io.bouckaert.kdav.storage.engine.part.ResourceDescriber
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem

/** Copies resources to a hidden place first, and then puts the copy where it is to go. */
internal class FileCopyStore(
    private val session: Session,
    private val files: ResourceFiles,
    private val fileSystem: FileSystem,
    private val describer: ResourceDescriber,
    private val ordering: MemberOrdering,
    private val versions: FileVersions,
    private val copier: TreeCopier,
    private val placement: CopyPlacement,
    private val hidden: HiddenPlaces,
) : CopyStore {
    override suspend fun copy(
        from: ResourcePath,
        to: ResourcePath,
        recurse: Boolean,
        lockTokens: Set<String>,
        position: Position?,
        version: String?,
        check: (source: Resource, destination: Resource?) -> Unit,
    ): TransferResult = session.io {
        val saved = version?.let { versions.readable(from, it) }
        val source = saved?.entry ?: files.existing(from)
        val checkSource = { current: Entry, destination: Resource? ->
            check(saved?.resource ?: describer.describe(current), destination)
        }
        val target = if (saved == null) files.destination(source, to) else files.newMember(to)
        val existing = fileSystem.entry(target)
        if (existing?.isSameFile(source) == true) throw StoreException(Reason.Forbidden)
        // Checked again when the copy is complete. Checking now saves a pointless copy.
        checkSource(source, existing?.let { describer.describe(it) })
        placement.requireToken(source, existing, target, to, lockTokens)
        ordering.requirePlace(target, position, lockTokens)

        // Changing something does not need permission to add to the collection that it is in.
        val isInside = existing != null && existing.isDirectory == source.isDirectory &&
            !fileSystem.permissions.canChange(target.parent)
        if (isInside && !source.isDirectory) {
            return@io placement.placeOver(source, existing, lockTokens, position, checkSource)
        }
        // A hidden copy, so that nobody sees half of it. Copying a collection into itself skips it.
        val place = if (isInside) hidden.within(target) else hidden.nextTo(target)
        place.use {
            val failures = copier.copy(source, from, place.path, to, recurse)
            val result = placement.place(files.existing(place.path), target, to, lockTokens, position) { replaced ->
                checkSource(files.existing(source.path), replaced?.let { describer.describe(it) })
            }
            if (result.failures.isEmpty()) TransferResult(result.created, failures, result.resource)
            else TransferResult(result.created, result.failures.map { it.requestedAs(to, files.pathOf(target)) })
        }
    }
}
