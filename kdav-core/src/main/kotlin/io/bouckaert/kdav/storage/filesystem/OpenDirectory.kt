package io.bouckaert.kdav.storage.filesystem

import java.nio.file.Path

/** A directory that is kept open. What is in it can then be found, even if the directory has been moved. */
internal interface OpenDirectory : AutoCloseable {
    fun rename(name: Path, newName: Path)

    /**
     * Deletes what is called [name], with everything in it. Symlinks in there are not followed. What the user may not
     * delete stays, and so does everything if something is mounted in there. Returns whether it is gone.
     *
     * To notice mounts, nothing in any other directory may have the same name.
     */
    fun delete(name: Path): Boolean

    override fun close()
}
