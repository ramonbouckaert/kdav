package io.bouckaert.kdav.storage.engine.operation

import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.filesystem.FileSystem
import java.io.IOException

/** Runs [block], and returns what it means for a store if that fails. Null if it does not. */
internal inline fun FileSystem.failureOf(block: () -> Unit): StoreException? = try {
    block()
    null
} catch (e: StoreException) {
    e
} catch (e: IOException) {
    StoreException(reasonFor(e), e)
}
