package io.bouckaert.kdav.storage.filesystem

import io.bouckaert.kdav.storage.Quota
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.attribute.FileTime

/** What is in files, and the room for it. */
internal interface FileContents {
    fun openToRead(path: Path): FileChannel

    /** Opens a file to change what is in it. */
    fun openToWrite(path: Path): FileChannel

    /** Creates a file, which must not exist, and opens it to write. If it [isPrivate], nobody else can read it. */
    fun create(path: Path, isPrivate: Boolean = false): FileChannel

    /** Makes [sink] start with everything in [source], and returns the size of that. The two can share their space. */
    fun clone(source: FileChannel, sink: FileChannel): Long

    fun setModified(path: Path, time: FileTime)

    /** The same figures as `df`. */
    fun quota(path: Path): Quota
}
