package io.bouckaert.kdav.storage.engine.hidden

import io.bouckaert.kdav.storage.metadata.ReservedNames
import java.nio.file.Path
import java.time.Instant
import java.time.InstantSource
import java.util.concurrent.ConcurrentHashMap

/** Which hidden places of a store are in use, and what is known about the others. */
internal class PlaceRegister(private val clock: InstantSource) {
    private val inUse: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** What nobody needs any more, but could not be deleted yet. */
    val leftovers: MutableSet<Path> = ConcurrentHashMap.newKeySet()

    /**
     * Since when there may be other leftovers, which have to be searched for. Null if there should be none. At first
     * nobody can tell, because an earlier process may have been stopped in the middle of something.
     */
    @Volatile
    var lostSince: Instant? = Instant.MIN
        private set

    /** Returns the name of a new place, which is in use until it is [released][release]. */
    fun take(): String = ReservedNames.temporary().also { inUse += it }

    fun release(name: String) {
        inUse -= name
    }

    fun isInUse(name: String): Boolean = name in inUse

    fun expectLost() {
        if (lostSince == null) lostSince = clock.instant()
    }

    fun expectNoneLost() {
        lostSince = null
    }
}
