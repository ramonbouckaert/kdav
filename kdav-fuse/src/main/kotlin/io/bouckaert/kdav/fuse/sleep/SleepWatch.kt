package io.bouckaert.kdav.fuse.sleep

import java.io.IOException
import java.time.Duration

/**
 * Calls [pause] before this computer goes to sleep, and [resume] when it is awake again.
 *
 * Linux first freezes all programs, and cannot do that with one that waits for a file of ours. We could be frozen
 * already, or have no network, because that is turned off before. Then nothing would answer, and the computer would
 * stay on and try again and again.
 */
internal class SleepWatch(
    private val connect: () -> SleepManager,
    private val pause: () -> Unit,
    private val resume: () -> Unit,
) {
    private var delay: AutoCloseable? = null
    private var isPaused = false

    /** Does that for as long as this process runs. */
    fun start() {
        Thread(::run, "sleep").apply { isDaemon = true }.start()
    }

    private fun run() {
        while (true) {
            try {
                connect().use(::watch)
            } catch (_: IOException) {
                // There is nothing that could tell us, or not anymore. Then it is as if this did not exist.
            }
            awake()
            Thread.sleep(RECONNECT_DELAY)
        }
    }

    private fun watch(manager: SleepManager) {
        try {
            while (true) {
                update(manager)
                manager.await()
            }
        } finally {
            endDelay() // or the computer would wait for us each time
        }
    }

    /**
     * If the computer could not go to sleep, it often tries again within milliseconds. So this first asks for a new
     * delay, and only then whether it is awake. Otherwise, it could be frozen just when we have begun to send requests.
     */
    fun update(manager: SleepManager) {
        if (delay == null) delay = manager.delay()
        if (!manager.isGoingToSleep()) return awake()
        if (!isPaused) pause()
        isPaused = true
        endDelay()
    }

    private fun endDelay() {
        delay?.close()
        delay = null
    }

    private fun awake() {
        if (isPaused) resume()
        isPaused = false
    }

    private companion object {
        val RECONNECT_DELAY: Duration = Duration.ofMinutes(1)
    }
}
