package io.bouckaert.kdav.storage.engine.file

import io.bouckaert.kdav.AccessRule
import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.metadata.ReservedNames
import java.nio.file.Path

/**
 * What a user may do at which paths: what the [rules] say, or if that is null, everything.
 *
 * This takes the paths of files, which have names as they are stored. A path in a request can have another spelling.
 */
internal class AllowedPaths(private val files: ResourceFiles, private val rules: List<AccessRule>?) {
    /** Whether there is anything that is not allowed. */
    val isLimited: Boolean get() = rules != null

    /**
     * What the user may do with [entry]. For a directory, to add and to remove are about what is in there, and are
     * included if that is allowed for anything whose path begins with this one. That can be more than there really is.
     */
    fun privileges(entry: Entry): Set<Privilege> {
        if (rules == null) return everything
        val path = textOf(entry.path, entry.isDirectory) ?: return everything
        if (!entry.isDirectory) return privileges(path)
        val ofMembers = rules.filter { it.canMatchWithin(path) }.flatMapTo(mutableSetOf()) { it.privileges }
        return privileges(path) - ofCollections + ofMembers.intersect(ofCollections)
    }

    private fun privileges(path: String): Set<Privilege> =
        rules.orEmpty().filter { it.matches(path) }.flatMapTo(mutableSetOf()) { it.privileges }

    /** Whether the user may do this with what is at [path], or for [Privilege.Bind], put something there. */
    fun allows(path: Path, isDirectory: Boolean, privilege: Privilege): Boolean {
        if (rules == null) return true
        val text = textOf(path, isDirectory) ?: return true
        return rules.any { privilege in it.privileges && it.matches(text) }
    }

    fun require(entry: Entry, vararg privileges: Privilege): Unit =
        require(entry.path, entry.isDirectory, *privileges)

    /** Fails unless the user may do all of this with what is at [path], or put something there. */
    fun require(path: Path, isDirectory: Boolean, vararg privileges: Privilege) {
        if (!privileges.all { allows(path, isDirectory, it) }) throw StoreException(Reason.NotPermitted)
    }

    /**
     * Whether it has to be checked what the user may do with something at [path] that is no resource. That can be a
     * symlink or a special file, but also nothing, if it has just been deleted.
     */
    fun mustCheckOther(path: Path): Boolean = isLimited && files.exists(path)

    /** Fails unless the user may know all that there is to [entry] itself: its properties, and what is in a file. */
    fun requireReadable(entry: Entry) {
        require(entry, Privilege.ReadProperties)
        if (!entry.isDirectory) require(entry, Privilege.ReadContent)
    }

    /**
     * Fails if the user could do more with something at [target] than at [source], where it is now. Another path would
     * otherwise be a way around the rules.
     */
    fun requireNoMore(source: Path, target: Path, isDirectory: Boolean) {
        val relevant = everything - ofCollections - if (isDirectory) setOf(Privilege.ReadContent) else emptySet()
        val isMore = relevant.any { allows(target, isDirectory, it) && !allows(source, isDirectory, it) }
        if (isMore) throw StoreException(Reason.NotPermitted)
    }

    /**
     * What a rule has to match. Null for hidden things, which are no resources. What the user may do with those is
     * checked where they come from and go to.
     */
    private fun textOf(path: Path, isDirectory: Boolean): String? {
        val names = files.pathOf(path).segments
        if (names.any { it in ReservedNames }) return null
        return names.joinToString("/", prefix = "/", postfix = if (isDirectory && names.isNotEmpty()) "/" else "")
    }

    private companion object {
        val everything = Privilege.entries.toSet()

        /** Those that belong to a collection in RFC 3744, but are about one of its members. */
        val ofCollections = setOf(Privilege.Bind, Privilege.Unbind)

        fun AccessRule.matches(path: String): Boolean = paths == null || paths.matches(path)

        /** False only if this cannot match any path that begins with that of a [directory]. */
        fun AccessRule.canMatchWithin(directory: String): Boolean =
            paths == null || paths.toPattern().matcher(directory).run { matches() || hitEnd() }
    }
}
