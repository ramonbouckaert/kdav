package io.bouckaert.kdav.storage.engine.operation

import java.nio.file.FileSystemException

/** Runs a [change] that only the owner of a file may make, after its content is written. For others it is left out. */
internal inline fun changeIfOwner(change: () -> Unit) {
    try {
        change()
    } catch (_: FileSystemException) {
        // Carry on, because the rest is done.
    }
}
