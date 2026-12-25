package io.bouckaert.kdav.storage.zfs

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.FileTime

/** What the file system says about a file or directory, as it is now or as it was in a snapshot. */
internal class Entry private constructor(
    val path: Path,
    val isDirectory: Boolean,
    val device: Long,
    val inode: Long,
    val size: Long,
    val modified: FileTime,
    /** When anything about this last changed, including attributes and permissions. No program can set it. */
    val changed: FileTime,
    val created: FileTime,
    links: Int,
    val mode: Int,
    val owner: Int,
    val group: Int,
) {
    val name: String get() = path.fileName.toString()

    /** Whether this is a file that anybody has permission to execute. */
    val isExecutable: Boolean get() = !isDirectory && mode and EXECUTE != 0

    /** The [mode] that lets everybody who can read this file execute it, or if not [isExecutable], nobody. */
    fun modeIf(isExecutable: Boolean): Int {
        val permissions = mode and PERMISSIONS
        // The bits to execute come two after those to read. If nobody can read the file, it is for the owner alone.
        val readers = permissions and READ shr 2
        return if (isExecutable) permissions or (if (readers == 0) OWNER_EXECUTE else readers)
        else permissions and EXECUTE.inv()
    }

    /** Whether this is a file with several paths, which RFC 5842 calls bindings. */
    val isShared: Boolean = !isDirectory && links > 1

    /** The same for every path of a file. */
    val file: Pair<Long, Long> get() = device to inode

    fun isSameFile(other: Entry) = file == other.file

    companion object {
        /** Everything in a mode but the type of file. */
        private const val PERMISSIONS = 0xFFF

        // The permissions of the owner, the group and everybody else, in one.
        private const val READ = 0x124
        private const val EXECUTE = 0x49
        private const val OWNER_EXECUTE = 0x40

        private const val ATTRIBUTES =
            "unix:isDirectory,isRegularFile,dev,ino,size,lastModifiedTime,ctime,creationTime,nlink,mode,uid,gid"

        /**
         * Null if there is nothing at [path], or if it is a symlink or special file. A file without any links is
         * nothing: it was deleted by another spelling of its name, and Linux has not noticed.
         */
        fun at(path: Path): Entry? {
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
    }
}
