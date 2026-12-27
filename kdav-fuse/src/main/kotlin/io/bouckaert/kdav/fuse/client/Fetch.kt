package io.bouckaert.kdav.fuse.client

import java.net.http.HttpResponse
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

/** A part of a file that is on its way. */
internal class Fetch(
    private val response: CompletableFuture<HttpResponse<Int>>,
    private val reception: Reception,
    private val part: (HttpResponse<Int>) -> Part,
) {
    /** Waits for it. Null if it does not come, for whatever reason: who asks for it once more will see that. */
    fun await(): Part? = try {
        part(response.get())
    } catch (_: ExecutionException) {
        null
    } catch (_: StatusException) {
        null
    } catch (_: CancellationException) {
        null
    }

    /** After this, nothing is written to the memory for it anymore. */
    fun cancel() {
        response.cancel(true)
        reception.close()
    }
}
