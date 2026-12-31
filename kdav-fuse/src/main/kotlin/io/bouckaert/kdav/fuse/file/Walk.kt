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

    /** When the program got to the [last] one, or to the start. */
    private var time = 0L

    /** What was expected then to follow. */
    private var expected = emptyList<String>()

    /** Whether the program has got there within a second, so that it can be expected to go on. */
    private var isGoing = false

    /** Whether the program also goes through what is in each folder, before it goes to the next one. */
    var isDeep = false
        private set

    /** The program has got the names now, and may start to go through them. */
    @Synchronized
    fun start() {
        time = now()
        isDeep = false
    }

    /** What the program may need soon, after it has gone into the one called [name]. Null if it goes nowhere else. */
    @Synchronized
    fun after(name: String): List<String>? = expected.takeIf { name == last && isGoing && now() - time < SOON }

    /** The program has gone from one to the next in the one called [name]. Returns whether it is on a way from here. */
    @Synchronized
    fun goDeep(name: String): Boolean {
        if (after(name) != null) isDeep = true
        return isDeep
    }

    /**
     * The program is at [name] now. Returns what it may need soon, if it follows a [succession] that is known. That are
     * at most [max].
     */
    @Synchronized
    fun next(name: String, succession: Succession?, max: Int = MAX): List<String> {
        if (name == last) return emptyList()
        // Programs also go back and forth between two, like when they copy from one folder to another.
        val isBack = name == before
        val step = maxOf(now() - time, 1)
        before = last
        last = name
        time = now()
        isGoing = step < SOON
        expected = if (isBack || succession == null) emptyList() else expect(name, succession, SOON / step, max)
        return expected
    }

    private fun expect(name: String, succession: Succession, count: Long, max: Int): List<String> {
        val next = before?.let { succession.after(it, name) }
        return if (next == null) succession.startingWith(name).take(first).toList()
        else next.take(minOf(count, max.toLong()).toInt()).toList()
    }

    companion object {
        /** At the same time. */
        const val MAX = 8
        private val SOON = Duration.ofSeconds(1).toNanos()
    }
}
