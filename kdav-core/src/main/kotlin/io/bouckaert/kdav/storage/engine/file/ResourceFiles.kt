package io.bouckaert.kdav.storage.engine.file

import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.filesystem.OpenListing
import io.bouckaert.kdav.storage.metadata.ReservedNames
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemException
import java.nio.file.Path

/**
 * Finds the files and directories that resources are kept in. Collections are directories and other resources are
 * regular files. Symlinks and special files are not resources, so nothing outside [root] is reachable.
 */
internal class ResourceFiles(val root: Path, private val files: FileSystem) {
    fun pathOf(entry: Entry): ResourcePath = pathOf(entry.path)

    /** The path of the resource that is kept in [file], or would be. */
    fun pathOf(file: Path): ResourcePath =
        ResourcePath(if (file == root) emptyList() else root.relativize(file).map { it.toString() })

    fun find(path: ResourcePath): Entry? = entriesTo(path).elementAtOrNull(path.segments.size)

    /** The first thing on the way to [path] that is not a directory. */
    fun firstFile(path: ResourcePath): Entry? = entriesTo(path).firstOrNull { !it.isDirectory }

    /**
     * What there is on the way to [path], from [root] on. This resolves one segment at a time, because the kernel would
     * follow symlinks in parent directories.
     */
    private fun entriesTo(path: ResourcePath): Sequence<Entry> = sequence {
        var entry = files.entry(root) ?: return@sequence
        yield(entry)
        for (name in path.segments) {
            if (!entry.isDirectory) return@sequence
            entry = placeOf(entry, name)?.let { files.entry(it) } ?: return@sequence
            yield(entry)
        }
    }

    /** Fails if there is no resource at [path]. */
    fun existing(path: ResourcePath): Entry = find(path) ?: throw StoreException(Reason.NotFound)

    /** Fails if there is no resource in [file]. */
    fun existing(file: Path): Entry = files.entry(file) ?: throw StoreException(Reason.NotFound)

    /** The present state of what was [found] earlier. Fails if it has been deleted or replaced since. */
    fun present(found: Entry): Entry =
        existing(found.path).also { if (!it.isSameFile(found)) throw StoreException(Reason.NotFound) }

    /** Whether [path] leads to the same file as [entry], even if the user cannot see that. */
    fun leadsTo(path: ResourcePath, entry: Entry): Boolean =
        files.asServer { find(path)?.isSameFile(entry) == true }

    /** Where the member of [directory] called [name] is, or would be. Null if no resource can have that name. */
    fun placeOf(directory: Entry, name: String): Path? =
        files.storedNames(directory)(name).takeUnless { it in ReservedNames }?.let { directory.path.resolve(it) }

    /** The same path with every name as it is stored, as far as there is something there that can be seen. */
    fun stored(path: ResourcePath): ResourcePath {
        var directory = files.entry(root)
        val segments = path.segments.map { name ->
            val place = directory?.takeIf { it.isDirectory }?.let { placeOf(it, name) }
            directory = try {
                place?.let { files.entry(it) }
            } catch (_: AccessDeniedException) {
                null
            }
            place?.fileName?.toString() ?: name
        }
        return ResourcePath(segments)
    }

    /** Where to put a resource that may not exist yet, in a collection that must. */
    fun newMember(path: ResourcePath): Path {
        if (path.isRoot) throw StoreException(Reason.IsCollection)
        val parent = find(path.parent)
        if (parent == null || !parent.isDirectory) throw StoreException(Reason.ParentNotFound)
        return placeOf(parent, path.name) ?: throw StoreException(Reason.NameNotAllowed)
    }

    /** Whether there is anything in [file], even if it is no resource. */
    fun exists(file: Path): Boolean = files.exists(file)

    /** Fails if there is anything at [target], also if it is no resource. */
    fun requireFree(target: Path) {
        if (!exists(target)) return
        throw StoreException(if (files.entry(target) == null) Reason.NameNotAllowed else Reason.AlreadyExists)
    }

    /** Where to put a copy of [source], or [source] itself if this [isMove]. */
    fun destination(source: Entry, path: ResourcePath, isMove: Boolean = false): Path {
        val from = pathOf(source)
        val to = stored(path)
        // Replacing it would delete the source, and nothing can be moved into itself.
        if (from.isWithin(to) || isMove && to.isWithin(from)) throw StoreException(Reason.Forbidden)
        return newMember(path)
    }

    /** Reads what is in [directory] one by one. [nextMember] says what that is. */
    fun read(directory: Entry): OpenListing = files.read(directory.path)

    /** The next member of the collection that this [listing] is of, or null if that was all. */
    fun nextMember(listing: OpenListing): Entry? =
        generateSequence { listing.next() }.filterNot { it in ReservedNames }.firstNotNullOfOrNull { files.entry(it) }

    fun membersOf(directory: Entry): List<Entry> = contentsOf(directory).mapNotNull { it.second }

    /** The paths of everything in [directory], with null for what is not a resource. */
    private fun contentsOf(directory: Entry): List<Pair<Path, Entry?>> =
        files.list(directory.path)
            .filterNot { it in ReservedNames }
            .sorted()
            .map { it to files.entry(it) }

    /** The collections that [entry] is in, from the inside out. */
    fun collectionsAbove(entry: Entry): Sequence<Entry> =
        generateSequence(entry.path.parent) { it.parent }
            .takeWhile { it.startsWith(root) }
            .mapNotNull { files.entry(it) }

    /**
     * Visits everything in [directory], at any depth, even what the user cannot see. Symlinks and special files are no
     * resources, so only [visitOther] gets those, and also what has just been deleted.
     */
    fun forEachWithin(directory: Entry, visitOther: (Path) -> Unit = {}, visit: (Entry) -> Unit) = files.asServer {
        val pending = ArrayDeque(listOf(directory).filter { it.isDirectory })
        while (pending.isNotEmpty()) {
            val contents = try {
                contentsOf(pending.removeLast())
            } catch (_: FileSystemException) {
                continue // unreadable, or just deleted
            }
            for ((path, member) in contents) {
                if (member == null) visitOther(path) else visit(member)
                if (member?.isDirectory == true) pending += member
            }
        }
    }
}
