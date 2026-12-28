package io.bouckaert.kdav.storage.engine.tree

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.storage.MoveStore
import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.TransferResult
import io.bouckaert.kdav.storage.engine.file.AllowedPaths
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.operation.Coordinator
import io.bouckaert.kdav.storage.engine.operation.Failures
import io.bouckaert.kdav.storage.engine.operation.Session
import io.bouckaert.kdav.storage.engine.operation.requestedAs
import io.bouckaert.kdav.storage.engine.part.FileUpdates
import io.bouckaert.kdav.storage.engine.part.LockTransfer
import io.bouckaert.kdav.storage.engine.part.MemberOrdering
import io.bouckaert.kdav.storage.engine.part.ResourceDescriber
import io.bouckaert.kdav.storage.engine.part.ResourceLocks
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import java.nio.file.Path

/** Moves resources by renaming them, so everything in a collection goes with it at once. */
internal class FileMoveStore(
    private val session: Session,
    private val files: ResourceFiles,
    private val paths: AllowedPaths,
    private val fileSystem: FileSystem,
    private val coordinator: Coordinator,
    private val describer: ResourceDescriber,
    private val locks: ResourceLocks,
    private val transfer: LockTransfer,
    private val ordering: MemberOrdering,
    private val updates: FileUpdates,
    private val removal: Removal,
    private val renaming: Renaming,
) : MoveStore {
    override suspend fun move(
        from: ResourcePath,
        to: ResourcePath,
        lockTokens: Set<String>,
        position: Position?,
        check: (source: Resource, destination: Resource?) -> Unit,
    ): TransferResult = session.io {
        val source = files.existing(from)
        val target = files.destination(source, to, isMove = true)
        coordinator.changeAffected({ renaming.find(source.path, target) }) { rename ->
            val replaced = rename.replaced
            val isSameFile = replaced?.isSameFile(rename.source) == true
            // With no other path, this is another spelling of its name.
            if (isSameFile && !rename.source.isShared) throw StoreException(Reason.Forbidden)
            check(describer.describe(rename.source), replaced?.let { describer.describe(it) })
            requirePossible(rename)
            locks.requirePathToken(rename.source, from, lockTokens)
            locks.requireToken(files.existing(source.path.parent), lockTokens)
            replaced?.let { locks.requirePathToken(it, to, lockTokens) }
            locks.requireToken(rename.parent, lockTokens)

            val failures = Failures(files, fileSystem)
            val lockedMembers = checkMembers(rename, lockTokens, failures)
            if (replaced != null) removal.findObstacles(target, rename.parent.device, lockTokens, failures)
            if (!failures.isEmpty()) {
                val requested = failures.all.map {
                    it.requestedAs(from, files.pathOf(rename.source)).requestedAs(to, files.pathOf(target))
                }
                return@io TransferResult(replaced == null, requested)
            }

            val renamed = source.name.takeIf { source.path.parent == target.parent }
            ordering.placing(rename.parent, target, rename.source, position, renamed) {
                if (isSameFile) {
                    // A rename would do nothing, because both are the same file already.
                    transfer.unlinking(rename.source) { fileSystem.delete(source.path) }
                } else {
                    move(rename)
                    // The source's own locks have stopped counting, but must not come back if it is moved back.
                    val locked = lockedMembers + rename.source
                    transfer.forget(locked.map { target.resolve(source.path.relativize(it.path)) })
                }
            }
            TransferResult(replaced == null, emptyList(), describer.describe(files.existing(target)))
        }
    }

    /** Finds likely failures before anything is changed. */
    private fun requirePossible(rename: Rename) {
        val source = rename.source
        requireAllowed(source.path, rename.target, source.isDirectory)
        renaming.requireAvailable(rename)
        val permissions = fileSystem.permissions
        val isPermitted = !permissions.isStuck(source) && permissions.canChange(source.path.parent) &&
            (!source.isDirectory || permissions.canChange(source.path))
        if (!isPermitted) throw StoreException(Reason.NotPermitted)
        // A rename would move what is mounted there only until it is next mounted.
        if (source.isDirectory && fileSystem.mountsWithin(source.path).isNotEmpty()) {
            throw StoreException(Reason.Forbidden)
        }
    }

    private fun requireAllowed(source: Path, target: Path, isDirectory: Boolean) {
        paths.require(source, isDirectory, Privilege.Unbind)
        paths.require(target, isDirectory, Privilege.Bind)
        paths.requireNoMore(source, target, isDirectory)
    }

    /**
     * Returns everything in the source that has locks of its own. Those that the client has no token for are
     * [failures], and so is everything that the user may not move from its old path to the new one. A symlink or
     * special file moves too, so that is a failure of the collection that it is in.
     */
    private fun checkMembers(rename: Rename, lockTokens: Set<String>, failures: Failures): List<Entry> {
        val source = rename.source
        val locked = mutableListOf<Entry>()
        fun requireAllowed(path: Path, isDirectory: Boolean) =
            requireAllowed(path, rename.target.resolve(source.path.relativize(path)), isDirectory)

        val checkOther = { path: Path ->
            if (paths.isLimited && fileSystem.exists(path)) {
                failures.collectOther(path) { requireAllowed(path, isDirectory = false) }
            }
        }
        files.forEachWithin(source, checkOther) { member ->
            val found = locks.at(member)
            if (found.isNotEmpty()) locked += member
            failures.collect(member) {
                requireAllowed(member.path, member.isDirectory)
                locks.requireToken(found, files.pathOf(member), lockTokens)
            }
        }
        return locked
    }

    private fun move(rename: Rename) {
        transfer.prepareMove(rename.source, rename.target, rename.parent, rename.replaced)
        renaming.replacing(rename) { fileSystem.move(rename.source.path, rename.target) }
        if (rename.replaced != null && rename.replacesFile) {
            updates.ensureNewer(rename.target, rename.replaced.modified)
        }
    }
}
