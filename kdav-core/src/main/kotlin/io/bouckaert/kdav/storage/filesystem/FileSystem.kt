package io.bouckaert.kdav.storage.filesystem

import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.SystemUser
import java.io.IOException

/**
 * All that kdav needs from the file system that a store is on, as one user can use it. Nothing here follows symlinks,
 * and whatever fails throws an [IOException].
 */
internal interface FileSystem : Identity, FileTree, FileContents {
    val attributes: ExtendedAttributes
    val permissions: FilePermissions
    val watcher: DirectoryWatcher

    /**
     * The same file system as [user] can use it, or if that is null, the Linux user that runs this process. Fails if
     * this process may not act as them.
     */
    fun actingAs(user: SystemUser?): FileSystem

    /** What it means for a store that something here failed with [e]. */
    fun reasonFor(e: IOException): StoreException.Reason
}
