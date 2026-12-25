package io.bouckaert.kdav.storage.engine.content

import io.bouckaert.kdav.storage.filesystem.FileSystem
import java.nio.channels.FileChannel
import java.nio.file.Path

/**
 * The temporary file that an upload goes to. One that [isElsewhere] is in the server's own temporary directory, because
 * the user may change the file that it is for but not add anything to the directory that it is in.
 */
internal class UploadFile(val path: Path, val isElsewhere: Boolean, private val fileSystem: FileSystem) {
    fun create(): FileChannel = asOwner { fileSystem.create(path, isPrivate = isElsewhere) }

    fun openToRead(): FileChannel = asOwner { fileSystem.openToRead(path) }

    fun delete() = asOwner { fileSystem.deleteIfExists(path) }

    private fun <T> asOwner(block: () -> T): T =
        if (isElsewhere) fileSystem.asServer(block) else fileSystem.asUser(block)
}
