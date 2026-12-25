package io.bouckaert.kdav.storage.engine.part

import io.bouckaert.kdav.storage.Lock
import io.bouckaert.kdav.storage.filesystem.Entry
import java.nio.file.Path

/** Keeps locks right when resources get other paths, or lose them. A lock stays at the path where it was taken out. */
internal interface LockTransfer {
    /**
     * Prepares [source] to be moved to [target], which is in [collection]. It gets the locks of what is [replaced].
     * Fails if the locks there conflict with those that files in [source] have because of their other paths.
     */
    fun prepareMove(source: Entry, target: Path, collection: Entry, replaced: Entry? = null)

    /** Prepares the file [source] to get another path, [target]. The rest is like [prepareMove]. */
    fun prepareBinding(source: Entry, target: Path, collection: Entry, replaced: Entry?)

    /** Gives [file] the [locks] of what it is about to be put in place of. */
    fun handOver(locks: List<Lock>, file: Path)

    /**
     * Runs [unlink], which removes [entry] from its collection. The file may have other paths, but locks that
     * were taken out here must go, or they would come back if the file did.
     */
    fun unlinking(entry: Entry, unlink: () -> Unit)

    /** Removes locks that no longer count from what is at [paths]. */
    fun forget(paths: List<Path>)
}
