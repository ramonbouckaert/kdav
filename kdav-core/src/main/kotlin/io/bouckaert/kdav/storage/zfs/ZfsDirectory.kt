package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.storage.filesystem.OpenDirectory
import io.bouckaert.kdav.storage.filesystem.SNAPSHOT_DIRECTORY
import io.bouckaert.kdav.storage.linux.Mount
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.attribute.BasicFileAttributeView

/** The directory that was at [path] when it was opened. After that, Linux knows it by a file descriptor. */
internal class ZfsDirectory(path: Path) : OpenDirectory {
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

    override fun rename(name: Path, newName: Path) = stream.move(place.resolve(name), stream, place.resolve(newName))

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
