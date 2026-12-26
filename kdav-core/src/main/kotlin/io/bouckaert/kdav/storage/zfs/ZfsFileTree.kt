package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileTree
import io.bouckaert.kdav.storage.filesystem.OpenDirectory
import io.bouckaert.kdav.storage.filesystem.OpenListing
import io.bouckaert.kdav.storage.filesystem.SNAPSHOT_DIRECTORY
import io.bouckaert.kdav.storage.linux.Mount
import io.bouckaert.kdav.storage.linux.NativeCalls
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.FileTime
import java.util.UUID

/** The files and directories on datasets that store names as [names] knows. */
internal class ZfsFileTree(private val names: StoredNames) : FileTree {
    /**
     * A file without any links is nothing: it was deleted by another spelling of its name, and Linux has not noticed.
     */
    override fun entry(path: Path): Entry? {
        val attributes: Map<String, Any?> = try {
            Files.readAttributes(path, ATTRIBUTES, NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return null
        }
        val isDirectory = attributes["isDirectory"] as Boolean
        val isResource = isDirectory || attributes["isRegularFile"] == true
        if (!isResource || attributes["nlink"] == 0) return null
        return Entry(
            path,
            isDirectory,
            attributes["dev"] as Long,
            attributes["ino"] as Long,
            attributes["size"] as Long,
            attributes["lastModifiedTime"] as FileTime,
            attributes["ctime"] as FileTime,
            attributes["creationTime"] as FileTime,
            attributes["nlink"] as Int,
            attributes["mode"] as Int,
            attributes["uid"] as Int,
            attributes["gid"] as Int,
        )
    }

    override fun exists(path: Path): Boolean = Files.exists(path, NOFOLLOW_LINKS)

    override fun list(directory: Path): List<Path> =
        read(directory).use { listing -> generateSequence { listing.next() }.toList() }

    override fun read(directory: Path): OpenListing = ZfsListing(directory)

    override fun open(directory: Path): OpenDirectory = ZfsDirectory(directory)

    override fun storedNames(directory: Entry): (String) -> String = names.of(directory)

    override fun mountsWithin(directory: Path): List<Path> =
        Mount.all().map { it.point }.filter { it != directory && it.startsWith(directory) }

    override fun id(path: Path): UUID? = try {
        NativeCalls.fileId(path)
    } catch (_: IllegalCallerException) {
        null // the application does not allow native calls
    }

    override fun createFile(path: Path) {
        Files.createFile(path)
    }

    override fun createDirectory(path: Path) {
        Files.createDirectory(path)
    }

    override fun link(path: Path, existing: Path) {
        Files.createLink(path, existing)
    }

    override fun move(source: Path, target: Path) {
        Files.move(source, target, ATOMIC_MOVE)
    }

    override fun delete(path: Path) = Files.delete(path)

    override fun deleteIfExists(path: Path) {
        Files.deleteIfExists(path)
    }

    private class ZfsListing(directory: Path) : OpenListing {
        private val stream = Files.newDirectoryStream(directory)
        private val paths = stream.iterator()

        override fun next(): Path? = try {
            if (paths.hasNext()) paths.next() else null
        } catch (e: DirectoryIteratorException) {
            throw e.cause!! // the IOException that it is about
        }

        override fun close() = stream.close()
    }

    /** The directory that was at [path] when it was opened. After that, Linux knows it by a file descriptor. */
    private class ZfsDirectory(path: Path) : OpenDirectory {
        private val stream: SecureDirectoryStream<Path>

        /** Where the directory is, as seen from the [stream]. */
        private val place: Path

        init {
            val opened = try {
                open(path)
            } catch (_: AccessDeniedException) {
                null // it takes permission to list it, so only the path is left to go by
            }
            stream = opened ?: open(path.root)
            place = if (opened == null) path else Path.of("")
        }

        override fun rename(name: Path, newName: Path) =
            stream.move(place.resolve(name), stream, place.resolve(newName))

        override fun delete(name: Path): Boolean = isGoneAfter {
            val path = place.resolve(name)
            // Whatever is mounted in there would be emptied too.
            if (stream.isDirectory(path) && Mount.all().any { name in it.point }) return false
            stream.deleteAll(path)
        }

        private fun SecureDirectoryStream<Path>.deleteAll(path: Path) {
            if (!isDirectory(path)) return deleteFile(path)
            newDirectoryStream(path, NOFOLLOW_LINKS).use { inside ->
                // Removing entries in .zfs would destroy snapshots. A failure does not stop the rest being deleted.
                val names = inside.map { it.fileName }.filterNot { it.toString() == SNAPSHOT_DIRECTORY }
                for (name in names) isGoneAfter { inside.deleteAll(name) }
            }
            deleteDirectory(path) // this fails if there is still something in it
        }

        private fun SecureDirectoryStream<Path>.isDirectory(path: Path): Boolean =
            getFileAttributeView(path, BasicFileAttributeView::class.java, NOFOLLOW_LINKS).readAttributes().isDirectory

        /** Runs [delete], and returns whether there is nothing left to be deleted. */
        private inline fun isGoneAfter(delete: () -> Unit): Boolean = try {
            delete()
            true
        } catch (_: NoSuchFileException) {
            true
        } catch (_: IOException) {
            false
        } catch (_: DirectoryIteratorException) {
            false
        }

        override fun close() = stream.close()

        private companion object {
            /** On Linux, Java always returns this kind of stream. */
            fun open(path: Path) = Files.newDirectoryStream(path) as SecureDirectoryStream<Path>
        }
    }

    private companion object {
        const val ATTRIBUTES =
            "unix:isDirectory,isRegularFile,dev,ino,size,lastModifiedTime,ctime,creationTime,nlink,mode,uid,gid"
    }
}
