package io.bouckaert.kdav.fuse.client

import io.bouckaert.kdav.compression.Coding
import java.io.IOException
import java.net.http.HttpHeaders

/**
 * How things are sent compressed between here and the server. [known] is what works on this computer, the best first.
 * Before the server has said that it can do the same, nothing but its lists is compressed.
 */
internal class ServerCodings(
    private val known: List<Coding>,
    private val now: () -> Long = System::nanoTime,
) {
    /** For the parts of files that the server sends. Null if they are not compressed. */
    @Volatile
    var ofParts: Coding? = null
        private set

    /** What the server has said that it takes, although it can still refuse it. */
    @Volatile
    private var promised: Coding? = null

    /** When the server has last refused what it had [promised]. */
    @Volatile
    private var refused: Long? = null

    /** For what is sent to the server. Null if that is not compressed. */
    private val ofBodies: Coding? get() = if (refused?.let { now() - it < PAUSE } == true) null else promised

    /** The value of `Accept-Encoding` for an answer that can be compressed (RFC 9110 section 12.5.3). */
    val accepted: String = known.joinToString { it.label }.ifEmpty { NOT_ENCODED }

    /**
     * The server says what it can do in the [headers] of its answer to OPTIONS. Parts of files are only compressed with
     * units of kdav's own, if those may be used ([hasOwnUnits]).
     */
    fun learn(headers: HttpHeaders, hasOwnUnits: Boolean = true) {
        val units = headers.list("Accept-Ranges")
        val codings = headers.list("Accept-Encoding")
        ofParts = known.find { hasOwnUnits && it.rangeUnit in units }
        promised = known.find { it.label in codings }
    }

    /**
     * Runs [action], which uses these, and gets the one for what it sends. If the server then refuses something because
     * it is compressed, this runs it again without that. There can be another server now than the one that has said
     * what it can do, or something on the way that changes headers, so parts are not asked for like that anymore. But
     * kdav also refuses bodies when it gets too many of them at once. That passes, and this can run for weeks, so they
     * are sent as they are only for a while.
     */
    fun <T> use(action: (ofBody: Coding?) -> T): T {
        var ofBody = ofBodies
        while (true) {
            val hadParts = ofParts != null
            try {
                return action(ofBody)
            } catch (e: IOException) {
                when {
                    hadParts && e is UnitRefusedException -> ofParts = null
                    ofBody != null && e is StatusException && e.status == Status.UNSUPPORTED -> {
                        refused = now()
                        ofBody = null
                    }
                    else -> throw e
                }
            }
        }
    }

    companion object {
        /** The name for no compression, which clients can ask for but not say that they have it. */
        const val NOT_ENCODED = "identity"

        /** How long nothing is compressed after a refusal, in nanoseconds: a minute. */
        private const val PAUSE = 60_000_000_000
    }
}
