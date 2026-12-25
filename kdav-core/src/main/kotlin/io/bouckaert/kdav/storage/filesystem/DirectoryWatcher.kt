package io.bouckaert.kdav.storage.filesystem

import java.nio.file.Path

/** Notices changes in directories, whoever makes them. */
internal interface DirectoryWatcher {
    /**
     * Calls [onChange] after every change to what is in [directory], until the result is closed. It gets the name of
     * what has changed, or null if that is unknown or if there will be no more calls because the directory is gone. It
     * runs on a thread that everybody shares, so it must not take long.
     *
     * This does not check whether the user may read the directory.
     */
    fun watch(directory: Path, onChange: (name: String?) -> Unit): AutoCloseable
}
