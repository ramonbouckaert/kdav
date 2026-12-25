package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileTree
import io.bouckaert.kdav.storage.filesystem.OpenDirectory
import io.bouckaert.kdav.storage.linux.Mount
import io.bouckaert.kdav.storage.linux.NativeCalls
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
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

    override fun list(directory: Path): List<Path> = try {
        Files.newDirectoryStream(directory).use { it.toList() }
    } catch (e: DirectoryIteratorException) {
        throw e.cause!! // the IOException that it is about
    }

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

    private companion object {
        const val ATTRIBUTES =
            "unix:isDirectory,isRegularFile,dev,ino,size,lastModifiedTime,ctime,creationTime,nlink,mode,uid,gid"
    }
}
