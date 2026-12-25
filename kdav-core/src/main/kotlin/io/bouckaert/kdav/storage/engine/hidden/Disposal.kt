package io.bouckaert.kdav.storage.engine.hidden

import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.filesystem.OpenDirectory
import java.io.IOException
import java.nio.file.Path

/** Deletes what is in hidden places. kdav made all of that itself, so this uses any permissions that it can get. */
internal class Disposal(private val fileSystem: FileSystem) {
    /** Deletes [path] from the directory that it is in, which is [opened]. Returns whether it is gone. */
    fun delete(path: Path, opened: OpenDirectory): Boolean {
        val delete = { opened.delete(path.fileName) }
        // Root can be without the power to change what belongs to others. Then it takes whoever made this to empty it,
        // and whoever owns the directory to delete it.
        return fileSystem.asServer(delete) || asOwnerOf(path, delete) || asOwnerOf(path.parent, delete)
    }

    private fun asOwnerOf(path: Path, delete: () -> Boolean): Boolean = try {
        val owned = fileSystem.asServer { fileSystem.entry(path) }
        owned != null && fileSystem.asOwnerOf(owned, delete)
    } catch (_: IOException) {
        false
    }
}
