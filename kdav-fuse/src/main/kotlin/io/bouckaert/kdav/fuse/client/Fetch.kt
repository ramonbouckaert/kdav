package io.bouckaert.kdav.fuse.client

import java.net.http.HttpResponse
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

/** A part of a file that is on its way. */
internal class Fetch(
    private val response: CompletableFuture<HttpResponse<Int>>,
    private val reception: Reception,
    part: (HttpResponse<Int>) -> Part,
) {
    /** The part when it has arrived, or the reason why it does not. */
    val part: CompletableFuture<Part> = response.thenApply(part)

    /** Waits for it. Null if it does not come, for whatever reason: who asks for it once more will see that. */
    fun await(): Part? = try {
        part.get()
    } catch (_: ExecutionException) {
        null
    }

    /** After this, nothing is written to the memory for it anymore. */
    fun cancel() {
        response.cancel(true)
        reception.close()
    }
}
