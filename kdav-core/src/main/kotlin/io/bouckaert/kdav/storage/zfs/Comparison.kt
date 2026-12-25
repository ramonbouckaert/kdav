package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.storage.Change
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.Path
import java.nio.file.attribute.FileTime

/** A file or directory as it is, or as it was in a snapshot. */
internal class Version(
    val path: Path,
    val isDirectory: Boolean,
    val inode: Long,
    val size: Long,
    val modified: FileTime,
    /** When anything about this last changed, including attributes and permissions. No program can set it. */
    val changed: FileTime,
)

/** A difference between two versions of a collection. The [path] is relative to the collection. */
internal class Difference(val path: List<String>, val kind: Change.Kind, val isDirectory: Boolean)

/**
 * Compares versions of a collection. This looks at every member, because `zfs diff` reports only one of the paths of
 * a file with several, and takes longer if much has changed.
 */
internal class Comparison(
    /** Where in the collection something else is mounted. That is in no snapshot of this dataset. */
    private val mounts: Set<List<String>>,
    private val isReadable: (Version) -> Boolean,
    /** What clients can set, other than the content. */
    private val attributes: (Version) -> Map<String, ByteArray>,
) {
    /** One path in both versions. At least one of them has something there. */
    private class Pair(val path: List<String>, val old: Version?, val new: Version?)

    /**
     * What is different in [new] from [old], or everything if that is null. With [recurse] this includes what is in
     * the collections in it. They come before their members, which are in the order of their names. What comes
     * [after] a path is what is left after everything up to and including that path.
     */
    fun differences(old: Path?, new: Path, recurse: Boolean, after: List<String>? = null) = sequence {
        val pending = ArrayDeque(pairs(emptyList(), old?.let { members(it) }, members(new)))
        while (pending.isNotEmpty()) {
            val pair = pending.removeFirst()
            val isDone = after != null && compare(pair.path, after) <= 0
            if (isDone && after.take(pair.path.size) != pair.path) continue
            val kind = kindOf(pair, recurse)
            if (kind != null && !isDone) yield(Difference(pair.path, kind, (pair.new ?: pair.old)!!.isDirectory))
            if (recurse && pair.new?.isDirectory == true && pair.path !in mounts) {
                val oldMembers = pair.old?.takeIf { it.isDirectory }?.let { members(it.path) }
                pending.addAll(0, pairs(pair.path, oldMembers, members(pair.new.path)))
            }
        }
    }

    /** Null if there is no difference. */
    private fun kindOf(pair: Pair, recurse: Boolean): Change.Kind? {
        val new = pair.new ?: return Change.Kind.Removed
        val isMount = pair.path in mounts
        // The directory that a mount hides is not the one that is seen there now.
        val isSame = pair.old != null && if (isMount) pair.old.isDirectory else isSame(pair.old, new)
        if (isSame) return null
        val isCovered = !recurse || !new.isDirectory || !isMount && isReadable(new)
        return if (isCovered) Change.Kind.Changed else Change.Kind.NotCovered
    }

    private fun isSame(old: Version, new: Version): Boolean {
        if (isIdentical(old, new)) return true
        if (old.inode != new.inode || old.isDirectory != new.isDirectory) return false
        // What is in a directory is compared separately.
        if (!new.isDirectory && (old.size != new.size || old.modified != new.modified)) return false
        if (isReadable(old) != isReadable(new)) return false
        val before = attributes(old)
        val now = attributes(new)
        return before.keys == now.keys && before.all { (name, value) -> value.contentEquals(now[name]) }
    }

    private fun isIdentical(old: Version, new: Version) = old.inode == new.inode && old.changed == new.changed

    /** Leaves out files that are the same, which are nearly all of them. */
    private fun pairs(directory: List<String>, old: Map<String, Version>?, new: Map<String, Version>?): List<Pair> =
        (old.orEmpty().keys + new.orEmpty().keys).sorted().mapNotNull { name ->
            val before = old?.get(name)
            val now = new?.get(name)
            val isSame = before != null && now != null && !now.isDirectory && isIdentical(before, now)
            if (isSame) null else Pair(directory + name, before, now)
        }

    /** Null if the user may not look in there. */
    private fun members(directory: Path): Map<String, Version>? = try {
        Files.newDirectoryStream(directory).use { it.toList() }
            .filterNot { isReserved(it.fileName.toString()) }
            .mapNotNull { path -> versionAt(path)?.let { path.fileName.toString() to it } }.toMap()
    } catch (_: AccessDeniedException) {
        null
    } catch (_: NoSuchFileException) {
        null // it has just been deleted
    } catch (_: NotDirectoryException) {
        null
    }

    private companion object {
        const val ATTRIBUTES = "unix:isDirectory,isRegularFile,ino,size,lastModifiedTime,ctime"

        /** Null if there is no resource there. */
        fun versionAt(path: Path): Version? {
            val attributes: Map<String, Any?> = try {
                Files.readAttributes(path, ATTRIBUTES, NOFOLLOW_LINKS)
            } catch (_: NoSuchFileException) {
                return null
            }
            val isDirectory = attributes["isDirectory"] as Boolean
            if (!isDirectory && attributes["isRegularFile"] != true) return null
            return Version(
                path,
                isDirectory,
                attributes["ino"] as Long,
                attributes["size"] as Long,
                attributes["lastModifiedTime"] as FileTime,
                attributes["ctime"] as FileTime,
            )
        }

        /** The order that members are visited in. */
        fun compare(path: List<String>, other: List<String>): Int =
            path.zip(other).firstNotNullOfOrNull { (a, b) -> a.compareTo(b).takeIf { it != 0 } }
                ?: path.size.compareTo(other.size)
    }
}
