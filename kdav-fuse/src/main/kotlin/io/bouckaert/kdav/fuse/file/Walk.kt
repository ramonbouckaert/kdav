package io.bouckaert.kdav.fuse.file

import java.time.Duration

/**
 * How a program goes through a folder, from one file to the next, or from one folder to the next. This guesses which
 * ones it needs within a second. If we ask for those now, the answers are there when it gets to them. If we asked for
 * more, they would be too old by then.
 */
internal class Walk(
    /** How many to expect after one that is at the end of an order, although the program may not need any other. */
    private val first: Int,
    private val now: () -> Long,
) {
    /** The last two. */
    private var before: String? = null
    private var last: String? = null

    /** When the program got to the [last] one. */
    private var time = 0L

    /** The program is at [name] now. Returns what it may need soon, if it follows a [succession] that is known. */
    @Synchronized
    fun next(name: String, succession: Succession?): List<String> {
        if (name == last) return emptyList()
        // Programs also go back and forth between two, like when they copy from one folder to another.
        val isBack = name == before
        val step = maxOf(now() - time, 1)
        before = last
        last = name
        time = now()
        if (isBack || succession == null) return emptyList()
        val next = before?.let { succession.after(it, name) }
        return if (next == null) succession.startingWith(name).take(first).toList()
        else next.take(minOf(SOON / step, MAX).toInt()).toList()
    }

    private companion object {
        /** At the same time. */
        const val MAX = 8L
        val SOON = Duration.ofSeconds(1).toNanos()
    }
}
