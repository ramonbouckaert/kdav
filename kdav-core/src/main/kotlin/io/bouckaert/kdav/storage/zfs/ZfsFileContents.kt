package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.storage.Quota
import io.bouckaert.kdav.storage.filesystem.FileContents
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions

/** What is in files on a dataset. */
internal object ZfsFileContents : FileContents {
    private val PRIVATE = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))

    override fun openToRead(path: Path): FileChannel = FileChannel.open(path, READ, NOFOLLOW_LINKS)

    override fun openToWrite(path: Path): FileChannel = FileChannel.open(path, WRITE, NOFOLLOW_LINKS)

    override fun create(path: Path, isPrivate: Boolean): FileChannel =
        if (isPrivate) FileChannel.open(path, setOf(CREATE_NEW, WRITE), PRIVATE)
        else FileChannel.open(path, CREATE_NEW, WRITE)

    /** Uses copy_file_range, which ZFS turns into a block clone. */
    override fun clone(source: FileChannel, sink: FileChannel, start: Long): Long {
        val size = source.size()
        var position = 0L
        while (position < size) {
            val count = source.transferTo(position, size - position, sink.position(start + position))
            if (count == 0L) break // another program has just truncated the source
            position += count
        }
        return position
    }

    override fun setModified(path: Path, time: FileTime) {
        Files.setLastModifiedTime(path, time)
    }

    override fun quota(path: Path): Quota {
        val store = Files.getFileStore(path)
        // Read separately, so a change in between can make the difference slightly wrong.
        return Quota(store.usableSpace, (store.totalSpace - store.unallocatedSpace).coerceAtLeast(0))
    }
}
