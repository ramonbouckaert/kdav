package io.bouckaert.kdav.fuse.client

import java.net.http.HttpResponse
import java.util.concurrent.CompletableFuture

/** A part of a file that is on its way. */
internal class Fetch(
    private val response: CompletableFuture<HttpResponse<Int>>,
    private val reception: Reception,
    part: (HttpResponse<Int>) -> Part,
) {
    /** The part when it has arrived, or the reason why it does not. */
    val part: CompletableFuture<Part> = response.thenApply(part)

    /** Waits for it. Null if it does not come. */
    fun await(): Part? = part.getOrNull()

    /** After this, nothing is written to the memory for it anymore. */
    fun cancel() {
        response.cancel(true)
        reception.close()
    }
}
