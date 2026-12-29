package io.bouckaert.kdav.storage.filesystem

import java.io.IOException

/**
 * Has [undo] take back one part of a change, because this is why another part has failed. If that fails too, such as on
 * a full disk, the other parts can still be undone, and what the client hears about is still the first failure.
 */
internal inline fun Exception.undoing(undo: () -> Unit) = try {
    undo()
} catch (e: IOException) {
    addSuppressed(e)
}
