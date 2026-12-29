package io.bouckaert.kdav.fuse.client

import java.util.concurrent.ExecutionException
import java.util.concurrent.Future

/** Waits for the answer. Null if there is none, for whatever reason: who asks once more will see that. */
internal fun <T> Future<T>.getOrNull(): T? = try {
    get()
} catch (_: ExecutionException) {
    null
}
