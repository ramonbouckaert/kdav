package io.bouckaert.kdav.storage.engine.part

import java.nio.file.Path

/** A place for one file or directory that no client can see. It has to be closed after use. */
internal interface HiddenPlace : AutoCloseable {
    val path: Path

    /**
     * Deletes whatever is still here, even if the directory above was moved, or if the user may not change that any
     * more. This does not fail: what cannot be deleted now is deleted later.
     */
    override fun close()
}
