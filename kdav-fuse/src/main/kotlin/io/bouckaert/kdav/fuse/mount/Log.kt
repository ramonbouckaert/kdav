package io.bouckaert.kdav.fuse.mount

import java.io.PrintStream
import java.time.Duration

/** Says what goes wrong, because programs only get a number for that. */
internal class Log(private val output: PrintStream = System.err, private val now: () -> Long = System::nanoTime) {
    private var last: String? = null
    private var time = 0L

    /** If the server is gone, everything fails for the same reason, so that is only said now and then. */
    @Synchronized
    fun failed(path: String, e: Throwable) {
        val reason = e.message ?: e.javaClass.simpleName
        if (reason == last && now() - time < PAUSE) return
        last = reason
        time = now()
        output.println("$path: $reason")
    }

    private companion object {
        val PAUSE = Duration.ofMinutes(1).toNanos()
    }
}
