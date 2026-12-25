package io.bouckaert.kdav.storage.engine.hidden

import io.bouckaert.kdav.storage.engine.operation.Session
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.metadata.ReservedNames
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.time.InstantSource

/**
 * Deletes what was left behind in hidden places anywhere in [root]. That happens if nobody was allowed to delete it at
 * the time, or if kdav was stopped in the middle of its work.
 */
internal class Leftovers(
    private val root: Path,
    private val session: Session,
    private val fileSystem: FileSystem,
    private val register: PlaceRegister,
    private val disposal: Disposal,
    private val clock: InstantSource,
) {
    suspend fun delete() {
        session.io { fileSystem.asServer { deleteKnown() } }
        val time = clock.instant() - PATIENCE
        val since = register.lostSince
        // A search can take a while, so there is none without a reason.
        if (since != null && since <= time) search(time)
    }

    private fun deleteKnown() {
        for (path in register.leftovers) {
            if (find(path) == null) register.expectLost() // the directory that it is in may have been moved
            else if (!delete(path)) continue
            register.leftovers.remove(path)
        }
    }

    /** Looks into every directory for leftovers that have not changed since [time], and deletes them. */
    private suspend fun search(time: Instant) {
        register.expectNoneLost() // already, because this can miss what gets lost in the meantime
        var isComplete = false
        try {
            val directories = ArrayDeque(listOf(root))
            while (directories.isNotEmpty()) {
                val directory = directories.removeLast()
                // Only one at a time, so that this can be cancelled when the server stops.
                directories += session.io { fileSystem.asServer { searchIn(directory, time) } }
            }
            isComplete = true
        } finally {
            if (!isComplete) register.expectLost()
        }
    }

    /** Returns the directories that are in [directory], because those have to be searched too. */
    private fun searchIn(directory: Path, time: Instant): List<Path> {
        val (reserved, others) = list(directory).partition { it.fileName.toString() in ReservedNames }
        for (path in reserved) {
            val name = path.fileName.toString()
            val isLeftover =
                ReservedNames.isReplaced(name) || ReservedNames.isTemporary(name) && !register.isInUse(name)
            if (isLeftover) find(path)?.let { deleteUnlessNew(it, time) }
        }
        return others.filter { find(it)?.isDirectory == true }
    }

    private fun deleteUnlessNew(leftover: Entry, time: Instant) {
        val path = leftover.path
        if (hasChangedSince(time, leftover)) {
            register.expectLost() // another process may be working on it, or was until a moment ago
        } else if (ReservedNames.isReplaced(leftover.name)) {
            logger.warn("Kept {}, which was to be replaced or removed, in case anything in it is needed", path)
        } else if (!delete(path)) {
            register.leftovers.add(path)
            logger.warn("Could not delete {} yet", path)
        }
    }

    private fun hasChangedSince(time: Instant, entry: Entry): Boolean =
        entry.changed.toInstant() > time ||
            entry.isDirectory && list(entry.path).any { path -> find(path)?.let { hasChangedSince(time, it) } == true }

    /** Returns whether [path] is gone. */
    private fun delete(path: Path): Boolean = try {
        val isGone = fileSystem.open(path.parent).use { disposal.delete(path, it) }
        if (isGone) logger.info("Deleted {}, which had been left behind", path)
        isGone
    } catch (_: IOException) {
        false
    }

    /** Null if there is no file or directory at [path], or no way to find out. */
    private fun find(path: Path): Entry? = try {
        fileSystem.entry(path)
    } catch (_: IOException) {
        null
    }

    /** What is in [directory], or nothing if that cannot be read. */
    private fun list(directory: Path): List<Path> = try {
        fileSystem.list(directory)
    } catch (_: IOException) {
        emptyList()
    }

    private companion object {
        /** How long something has to stay the same before it is certain that no other process is working on it. */
        val PATIENCE: Duration = Duration.ofDays(1)

        val logger = LoggerFactory.getLogger(Leftovers::class.java)!!
    }
}
