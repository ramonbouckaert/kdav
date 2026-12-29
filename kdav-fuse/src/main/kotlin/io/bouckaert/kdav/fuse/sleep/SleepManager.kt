package io.bouckaert.kdav.fuse.sleep

import java.io.IOException

/** What decides when this computer goes to sleep. If it cannot be reached anymore, everything is an [IOException]. */
internal interface SleepManager : AutoCloseable {
    /** Whether it is going to sleep, or has not said yet that it is awake again. */
    fun isGoingToSleep(): Boolean

    /**
     * From now on, it goes to sleep only after this has been closed, or if that takes too long. Null if that is
     * refused, for example because it is already going to sleep.
     */
    fun delay(): AutoCloseable?

    /** Waits until [isGoingToSleep] can be different. */
    fun await()
}
