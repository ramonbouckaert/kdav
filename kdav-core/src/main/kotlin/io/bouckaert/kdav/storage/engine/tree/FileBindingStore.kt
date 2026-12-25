package io.bouckaert.kdav.storage.engine.tree

import io.bouckaert.kdav.storage.BindingStore
import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourceFailure
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.operation.Coordinator
import io.bouckaert.kdav.storage.engine.operation.Failures
import io.bouckaert.kdav.storage.engine.operation.Session
import io.bouckaert.kdav.storage.engine.operation.requestedAs
import io.bouckaert.kdav.storage.engine.part.LockTransfer
import io.bouckaert.kdav.storage.engine.part.MemberOrdering
import io.bouckaert.kdav.storage.engine.part.ResourceDescriber
import io.bouckaert.kdav.storage.engine.part.ResourceLocks
import io.bouckaert.kdav.storage.filesystem.FileSystem

/** Gives files several paths with hard links. */
internal class FileBindingStore(
    private val session: Session,
    private val files: ResourceFiles,
    private val fileSystem: FileSystem,
    private val coordinator: Coordinator,
    private val describer: ResourceDescriber,
    private val locks: ResourceLocks,
    private val transfer: LockTransfer,
    private val ordering: MemberOrdering,
    private val removal: Removal,
    private val renaming: Renaming,
) : BindingStore {
    override suspend fun bind(
        from: ResourcePath,
        to: ResourcePath,
        lockTokens: Set<String>,
        position: Position?,
        check: (source: Resource, destination: Resource?) -> Unit,
    ): Boolean = session.io {
        val source = files.existing(from)
        if (source.isDirectory) throw StoreException(Reason.IsCollection) // a directory cannot have hard links
        val target = files.newMember(to)
        coordinator.changeAffected({ renaming.find(source.path, target) }) { rename ->
            val replaced = rename.replaced
            check(describer.describe(rename.source), replaced?.let { describer.describe(it) })
            locks.requireToken(rename.parent, lockTokens)
            replaced?.let { locks.requireToken(locks.at(it), to, lockTokens) }
            if (replaced?.isSameFile(rename.source) == true) {
                ordering.updating(replaced, position) {}
                return@io false
            }
            renaming.requireAvailable(rename)
            if (replaced != null) removal.requirePossible(target, rename.parent, lockTokens)
            ordering.placing(rename.parent, target, rename.source, position) { link(rename) }
            replaced == null
        }
    }

    private fun link(rename: Rename) {
        transfer.prepareBinding(rename.source, rename.target, rename.parent, rename.replaced)
        // Linked under a hidden name first, because only a rename can replace something.
        val link = files.temporarySibling(rename.target)
        try {
            fileSystem.link(link, rename.source.path)
            renaming.replacing(rename) { fileSystem.move(link, rename.target) }
        } finally {
            fileSystem.deleteIfExists(link)
        }
    }

    override suspend fun unbind(path: ResourcePath, lockTokens: Set<String>): Unit = session.io {
        if (path.isRoot) throw StoreException(Reason.Forbidden)
        val entry = files.existing(path)
        val parent = files.existing(entry.path.parent)
        coordinator.change(listOf(entry, parent)) {
            val current = files.existing(entry.path)
            locks.requireToken(parent, lockTokens)
            locks.requireToken(locks.at(current), path, lockTokens)
            removal.requirePossible(current.path, parent, lockTokens)
            if (current.isDirectory) {
                // It goes all at once this way.
                val aside = files.temporarySibling(current.path)
                fileSystem.move(current.path, aside)
                removal.discard(aside)
            } else {
                transfer.unlinking(current) { fileSystem.delete(current.path) }
            }
        }
    }

    override suspend fun delete(
        path: ResourcePath,
        lockTokens: Set<String>,
        check: (Resource?) -> Unit,
    ): List<ResourceFailure> = session.io {
        if (path.isRoot) throw StoreException(Reason.Forbidden)
        val entry = files.existing(path)
        val failures = Failures(files, fileSystem)
        coordinator.change(entry) {
            val current = files.existing(entry.path)
            check(describer.describe(current))
            val parent = files.existing(entry.path.parent)
            locks.requireToken(locks.at(current), path, lockTokens)
            locks.requireToken(parent, lockTokens)
            removal.delete(current.path, parent.device, lockTokens, failures)
        }
        failures.all.map { it.requestedAs(path, files.pathOf(entry)) }
    }
}
