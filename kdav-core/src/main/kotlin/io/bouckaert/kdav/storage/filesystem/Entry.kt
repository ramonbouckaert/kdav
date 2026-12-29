package io.bouckaert.kdav.storage.filesystem

import java.nio.file.Path
import java.nio.file.attribute.FileTime

/** What the file system says about a file or directory, as it is now or as it was in a snapshot. */
internal class Entry(
    val path: Path,
    val isDirectory: Boolean,
    val device: Long,
    val inode: Long,
    val size: Long,
    val modified: FileTime,
    /** When anything about this last changed, including attributes and permissions. No program can set it. */
    val changed: FileTime,
    val created: FileTime,
    private val links: Int,
    val mode: Int,
    val owner: Int,
    val group: Int,
) {
    val name: String get() = path.fileName.toString()

    /** Whether this is a file that anybody has permission to execute. */
    val isExecutable: Boolean get() = !isDirectory && mode and EXECUTE != 0

    /** Whether this is a file with several paths, which RFC 5842 calls bindings. */
    val isShared: Boolean = !isDirectory && links > 1

    /** The same for every path of a file. */
    val file: Pair<Long, Long> get() = device to inode

    fun isSameFile(other: Entry) = file == other.file

    /** The same, but as if it had been [modified] at that time. */
    fun modifiedAt(modified: FileTime) =
        Entry(path, isDirectory, device, inode, size, modified, changed, created, links, mode, owner, group)

    companion object {
        /** The permissions of the owner, the group and everybody else to execute a file, in one. */
        const val EXECUTE = 0x49
    }
}
