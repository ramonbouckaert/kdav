package io.bouckaert.kdav.storage.engine.tree

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.engine.file.AllowedPaths
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.operation.Failures
import io.bouckaert.kdav.storage.engine.part.LockTransfer
import io.bouckaert.kdav.storage.engine.part.ResourceLocks
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.filesystem.SNAPSHOT_DIRECTORY
import io.bouckaert.kdav.storage.filesystem.undoing
import io.bouckaert.kdav.storage.metadata.ReservedNames
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Path

/** Deletes files, and directories with everything in them. */
internal class Removal(
    private val files: ResourceFiles,
    private val paths: AllowedPaths,
    private val fileSystem: FileSystem,
    private val locks: ResourceLocks,
    private val transfer: LockTransfer,
) {
    /**
     * Finds what would stop [path] and everything in it being deleted. The [device] is the dataset that it should be
     * on: a mount point cannot be removed.
     */
    fun findObstacles(path: Path, device: Long, lockTokens: Set<String>, failures: Failures) {
        val entry = fileSystem.entry(path) ?: return failures.collectOther(path) { requireOther(path, path) }
        failures.collect(entry) {
            paths.require(entry, Privilege.Unbind)
            if (entry.device != device) throw StoreException(Reason.Forbidden)
            val permissions = fileSystem.permissions
            if (permissions.isStuck(entry) || !permissions.canChange(path.parent)) {
                throw StoreException(Reason.NotPermitted)
            }
            locks.requirePathToken(entry, files.pathOf(entry), lockTokens)
            if (entry.isDirectory) for (child in childrenOf(path)) findObstacles(child, device, lockTokens, failures)
        }
    }

    /** Fails if there is a symlink or special file at [path] that the user may not delete from its [place]. */
    private fun requireOther(path: Path, place: Path) {
        if (paths.isLimited && fileSystem.exists(path)) paths.require(place, isDirectory = false, Privilege.Unbind)
    }

    /** Everything but `.zfs`: removing entries in there would destroy snapshots. */
    private fun childrenOf(directory: Path) =
        fileSystem.list(directory).filterNot { it.fileName.toString() == SNAPSHOT_DIRECTORY }

    /** Fails if [path], which is in [parent], or anything in it cannot be deleted. */
    fun requirePossible(path: Path, parent: Entry, lockTokens: Set<String>) {
        val obstacles = Failures(files, fileSystem)
        findObstacles(path, parent.device, lockTokens, obstacles)
        obstacles.requireNone()
    }

    /**
     * Returns whether [path] is gone. A directory is kept if anything in it could not be deleted. If it has been hidden,
     * [place] is where it was before, because that decides whether the user may delete it.
     */
    fun delete(
        path: Path,
        device: Long,
        lockTokens: Set<String>,
        failures: Failures,
        place: Path = path,
    ): Boolean {
        var isGone = false
        val entry = fileSystem.entry(path)
        if (entry == null) {
            failures.collectOther(path) {
                requireOther(path, place)
                fileSystem.deleteIfExists(path)
                isGone = true
            }
            return isGone
        }
        failures.collect(entry) {
            paths.require(place, entry.isDirectory, Privilege.Unbind)
            // Never empty a dataset that is mounted inside this one: its mount point cannot be removed.
            if (entry.device != device) throw StoreException(Reason.Forbidden)
            locks.requirePathToken(entry, files.pathOf(entry), lockTokens)
            // A failure does not stop the rest being deleted.
            val isEmpty = !entry.isDirectory ||
                childrenOf(path)
                    .map { delete(it, device, lockTokens, failures, place.resolve(it.fileName)) }
                    .all { it }
            if (isEmpty) {
                transfer.unlinking(entry) { fileSystem.deleteIfExists(path) }
                isGone = true
            }
        }
        return isGone
    }

    /**
     * Deletes something that is hidden, as far as possible, and returns whether it was there and is gone. If it was
     * not always hidden, [place] is where it was before.
     */
    fun discard(hidden: Path, place: Path = hidden): Boolean {
        val entry = fileSystem.entry(hidden) ?: return false
        return delete(hidden, entry.device, emptySet(), Failures(files, fileSystem), place)
    }

    /**
     * Deletes the directory at [path] with everything in it. It is hidden first, so to everybody else it goes at once.
     * [replace] can then put something in its place. If that fails, the directory comes back.
     *
     * Others may have added something since it was checked what the user may delete. That is not lost, but stays
     * hidden.
     */
    fun deleteAtOnce(path: Path, replace: () -> Unit = {}) {
        val aside = path.resolveSibling(ReservedNames.replaced())
        fileSystem.open(path.parent).use { parent ->
            parent.rename(path.fileName, aside.fileName)
            try {
                replace()
            } catch (e: IOException) {
                e.undoing { parent.rename(aside.fileName, path.fileName) }
                throw e
            }
            if (discard(aside, path)) return
            // This is for the rest if the parent has been moved. It would also delete what the user may not
            // delete.
            if (paths.isLimited || !parent.delete(aside.fileName)) {
                logger.warn("Could not delete all of {}. The rest is {}", path, aside)
            }
        }
    }

    private companion object {
        val logger = LoggerFactory.getLogger(Removal::class.java)!!
    }
}
