package io.bouckaert.kdav.storage.engine.file

import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.metadata.ReservedNames
import java.nio.file.Path

/**
 * The paths that a user may do anything with: those that the [pattern] matches as a whole, or if it is null, all of
 * them. [io.bouckaert.kdav.User.paths] says what they look like.
 *
 * This takes the paths of files, which have names as they are stored. A path in a request can have another spelling.
 */
internal class AllowedPaths(private val files: ResourceFiles, private val pattern: Regex?) {
    /** Whether there are any paths that are not allowed. */
    val isLimited: Boolean get() = pattern != null

    operator fun contains(entry: Entry): Boolean = allows(entry.path, entry.isDirectory)

    /** Whether the user may do anything with what is at [path], or put something there. */
    fun allows(path: Path, isDirectory: Boolean): Boolean {
        if (pattern == null) return true
        val names = files.pathOf(path).segments
        // Hidden things are no resources. What the user may do with those is checked where they come from and go to.
        if (names.any { it in ReservedNames }) return true
        val end = if (isDirectory && names.isNotEmpty()) "/" else ""
        return pattern.matches(names.joinToString("/", prefix = "/", postfix = end))
    }

    fun require(entry: Entry): Unit = require(entry.path, entry.isDirectory)

    /** Fails unless the user may do something with what is at [path], or put something there. */
    fun require(path: Path, isDirectory: Boolean) {
        if (!allows(path, isDirectory)) throw StoreException(Reason.NotPermitted)
    }
}
