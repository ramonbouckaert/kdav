package io.bouckaert.kdav.storage.engine.file

import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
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

    /** Resolves one segment at a time, because the kernel would follow symlinks in parent directories. */
    fun find(path: ResourcePath): Entry? {
        var entry = files.entry(root) ?: return null
        for (name in path.segments) {
            if (!entry.isDirectory) return null
            entry = files.entry(placeOf(entry, name) ?: return null) ?: return null
        }
        return entry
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

    /** The first thing on the way to [path] that is not a directory. */
    fun firstFile(path: ResourcePath): Entry? {
        var entry = files.entry(root) ?: return null
        for (name in path.segments) {
            entry = files.entry(placeOf(entry, name) ?: return null) ?: return null
            if (!entry.isDirectory) return entry
        }
        return null
    }

    /** Where the member of [directory] called [name] is, or would be. Null if no resource can have that name. */
    fun placeOf(directory: Entry, name: String): Path? =
        files.storedNames(directory)(name).takeUnless { it in ReservedNames }?.let { directory.path.resolve(it) }

    /** Where the resource at [path] would be, going only by the names in that. */
    fun placeNamed(path: ResourcePath): Path = path.segments.fold(root) { directory, name -> directory.resolve(name) }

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

    /** Where to put a copy of [source], or [source] itself. */
    fun destination(source: Entry, path: ResourcePath): Path {
        // Replacing it would delete the source.
        if (pathOf(source).isWithin(stored(path))) throw StoreException(Reason.Forbidden)
        return newMember(path)
    }

    /** A new hidden place next to [target], where something inherits the right default ACL and can be linked. */
    fun temporarySibling(target: Path): Path = temporaryMember(target.parent)

    fun temporaryMember(directory: Path): Path = directory.resolve(ReservedNames.temporary())

    fun membersOf(directory: Entry): List<Entry> =
        files.list(directory.path)
            .filterNot { it.fileName.toString() in ReservedNames }
            .sorted()
            .mapNotNull { files.entry(it) }

    /** The collections that [entry] is in, from the inside out. */
    fun collectionsAbove(entry: Entry): Sequence<Entry> =
        generateSequence(entry.path.parent) { it.parent }
            .takeWhile { it.startsWith(root) }
            .mapNotNull { files.entry(it) }

    /** Visits everything in [directory], at any depth, even what the user cannot see. */
    fun forEachWithin(directory: Entry, visit: (Entry) -> Unit) = files.asServer {
        val pending = ArrayDeque(listOf(directory).filter { it.isDirectory })
        while (pending.isNotEmpty()) {
            val members = try {
                membersOf(pending.removeLast())
            } catch (_: FileSystemException) {
                continue // unreadable, or just deleted
            }
            for (member in members) {
                visit(member)
                if (member.isDirectory) pending += member
            }
        }
    }
}
