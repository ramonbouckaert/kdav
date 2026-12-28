package io.bouckaert.kdav.storage.engine.tree

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.storage.BindingStore
import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourceFailure
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.engine.file.AllowedPaths
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.operation.Coordinator
import io.bouckaert.kdav.storage.engine.operation.Failures
import io.bouckaert.kdav.storage.engine.operation.Session
import io.bouckaert.kdav.storage.engine.operation.requestedAs
import io.bouckaert.kdav.storage.engine.part.HiddenPlaces
import io.bouckaert.kdav.storage.engine.part.LockTransfer
import io.bouckaert.kdav.storage.engine.part.MemberOrdering
import io.bouckaert.kdav.storage.engine.part.ResourceDescriber
import io.bouckaert.kdav.storage.engine.part.ResourceLocks
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem

/** Gives files several paths with hard links. */
internal class FileBindingStore(
    private val session: Session,
    private val files: ResourceFiles,
    private val paths: AllowedPaths,
    private val fileSystem: FileSystem,
    private val coordinator: Coordinator,
    private val describer: ResourceDescriber,
    private val locks: ResourceLocks,
    private val transfer: LockTransfer,
    private val ordering: MemberOrdering,
    private val removal: Removal,
    private val renaming: Renaming,
    private val hidden: HiddenPlaces,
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
        // Or they could give others what they may not have themselves.
        paths.require(source, Privilege.Read)
        paths.require(target, isDirectory = false, Privilege.Bind)
        paths.requireNoMore(source.path, target, isDirectory = false)
        coordinator.changeAffected({ renaming.find(source.path, target) }) { rename ->
            val replaced = rename.replaced
            check(describer.describe(rename.source), replaced?.let { describer.describe(it) })
            locks.requireToken(rename.parent, lockTokens)
            replaced?.let { locks.requirePathToken(it, to, lockTokens) }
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
        hidden.nextTo(rename.target).use { link ->
            fileSystem.link(link.path, rename.source.path)
            renaming.replacing(rename) { fileSystem.move(link.path, rename.target) }
        }
    }

    override suspend fun unbind(path: ResourcePath, lockTokens: Set<String>): Unit = session.io {
        if (path.isRoot) throw StoreException(Reason.Forbidden)
        coordinator.changeAffected({ findMember(path) }) { (current, parent) ->
            locks.requireToken(parent, lockTokens)
            locks.requirePathToken(current, path, lockTokens)
            removal.requirePossible(current.path, parent, lockTokens)
            if (current.isDirectory) removal.deleteAtOnce(current.path)
            else transfer.unlinking(current) { fileSystem.delete(current.path) }
        }
    }

    private fun findMember(path: ResourcePath): Member {
        val entry = files.existing(path)
        return Member(entry, files.existing(entry.path.parent))
    }

    override suspend fun delete(
        path: ResourcePath,
        lockTokens: Set<String>,
        check: (Resource?) -> Unit,
    ): List<ResourceFailure> = session.io {
        if (path.isRoot) throw StoreException(Reason.Forbidden)
        coordinator.change(path) { current ->
            check(describer.describe(current))
            val parent = files.existing(current.path.parent)
            locks.requirePathToken(current, path, lockTokens)
            locks.requireToken(parent, lockTokens)
            val failures = Failures(files, fileSystem)
            removal.delete(current.path, parent.device, lockTokens, failures)
            failures.all.map { it.requestedAs(path, files.pathOf(current)) }
        }
    }

    /** Something in a collection, which is its [parent]. */
    private data class Member(val entry: Entry, val parent: Entry) : Coordinator.Affected {
        override val entries: List<Entry> get() = listOf(entry, parent)
    }
}
