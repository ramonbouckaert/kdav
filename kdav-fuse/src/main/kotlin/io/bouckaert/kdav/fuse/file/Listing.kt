package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes
import java.time.Duration
import java.util.concurrent.CancellationException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * What the server says is in the folder at [path]. One thread adds that while it arrives. Programs get what is there by
 * then, and it also has the answers to questions about single files.
 *
 * Files can change at any time, so this is taken to be right for only two seconds after all of it has arrived. Nothing
 * else decides how long that is.
 */
internal class Listing(
    val path: String = "/",
    /** What [KernelView.change] was before the server was asked for this. */
    val change: Long = 0,
    /** Whether we have also asked for the lists of all folders in this one. */
    val isDeep: Boolean = false,
    /** When the server was asked, unless that is now. */
    asked: Long? = null,
    private val now: () -> Long = System::nanoTime,
) : AutoCloseable {
    /** When the server was asked. */
    val time = asked ?: now()
    private val lock = ReentrantLock()

    /** That something has changed in here. */
    private val news = lock.newCondition()
    private val entries = Entries()

    /** The attributes of the folder itself. Null until the server has said them, which it mostly does first. */
    private var folder: Attributes? = null

    /** When the first file came, or it was clear that there is none. */
    private var start: Long? = null

    /** When something last came. */
    private var last = time

    /** For how long before that nothing could come, because nobody wanted it. */
    private var pause = 0L

    /** Whether everything is there, or the rest is lost. */
    private var hasEnded = false

    /** How many programs read this, and how many questions wait for something in it. */
    private var readers = 0
    private var questions = 0

    /** When there was last a question. */
    private var asked: Long? = null

    /** A program that asks for one file after the other may need any of them next, also if the last ones were here. */
    private val isWanted get() = readers > 0 || questions > 0 || asked.let { it != null && now() - it < SOON }

    /** Whether nobody needs the rest anymore. */
    private var isClosed = false
    private val isArriving get() = !hasEnded && !isClosed

    /** Why the rest is missing. */
    @Volatile
    var failure: Throwable? = null
        private set

    /** How long it has taken until there was nothing more to come. */
    @Volatile
    var duration = 0L
        private set

    /** How long it has taken until something came. For a small list, that is nearly all. */
    val delay: Long get() = lock.withLock { (start ?: last) - time }

    /** How many files there are by now. */
    @Volatile
    var count = 0
        private set

    /** In which order programs may use the files in here, and the folders. Only for a list that [isComplete]. */
    val files by lazy { successionOf { it.isFile } }
    val folders by lazy { successionOf { it.isFolder } }

    private fun successionOf(isIncluded: (Attributes) -> Boolean): Succession {
        val names = mutableListOf<String>()
        forEachFrom(0) { entry ->
            if (entry.name !in DOTS && isIncluded(entry.attributes)) names += entry.name
            true
        }
        return Succession(names)
    }

    /**
     * Adds everything that [read] finds, until it returns or fails. The folder itself has an empty name. After [MANY]
     * files, this waits until somebody wants more, and fails if that takes too long.
     */
    fun fill(read: (found: (name: String, attributes: Attributes) -> Unit) -> Unit) {
        val failure = try {
            read(::add)
            null
        } catch (e: Throwable) { // whatever it is, because programs would wait forever
            e
        }
        end(failure)
    }

    /** Nothing more comes. If there is a [failure], something is missing. Only the first call counts. */
    fun end(failure: Throwable? = null): Unit = lock.withLock {
        if (hasEnded) return
        if (failure == null) {
            addDots()
            last = now()
        }
        if (start == null) start = last
        hasEnded = true
        duration = last - time - pause
        this.failure = failure
        news.signalAll()
    }

    /**
     * The server has not sent this with another list, for which nobody should get an error. So this ends only if no
     * program waits for it, and otherwise returns false. Then it has to be asked for alone.
     */
    fun giveUp(): Boolean = lock.withLock {
        if (!hasEnded && (readers > 0 || questions > 0)) return false
        isClosed = true
        end(CancellationException("The server has left out $path"))
        true
    }

    /** Adds what the server says about something in the folder, or about that itself if the [name] is empty. */
    fun add(name: String, attributes: Attributes) = lock.withLock {
        awaitInterest()
        last = now()
        if (start == null) start = last
        if (name.isEmpty()) folder = attributes
        addDots()
        if (name.isNotEmpty()) append(name, attributes)
        news.signalAll()
    }

    private fun awaitInterest() {
        val before = now()
        while (count >= MANY && !isWanted && !isClosed) {
            if (rest > 0) news.awaitNanos(rest) else isClosed = true
        }
        if (isClosed) throw CancellationException("Nobody needs the rest of $path")
        // The server may have sent it long before.
        pause += now() - before
    }

    /** For how much longer this is taken to be right, in nanoseconds. */
    private val rest get() = CURRENT - pause - (now() - last)

    /**
     * Adds the two names that every folder has: for itself, and for the one that it is in. A program that gets them
     * believes that there is such a folder, so the server has to say that first.
     */
    private fun addDots() = lock.withLock {
        if (count == 0) for (name in DOTS) append(name, Attributes(isFolder = true))
    }

    private fun append(name: String, attributes: Attributes) {
        entries.add(name, attributes)
        count++
    }

    /**
     * Calls [take] with everything that is there from [position] on, for as long as that returns true. If there is
     * nothing yet, this waits. If the rest has been lost, this fails, but only when nothing is left.
     */
    fun forEachFrom(position: Long, take: (Entries.Entry) -> Boolean) {
        await(position)
        var next = position
        do {
            val start = next
            for (entry in lock.withLock { entries.from(start) }) {
                if (!take(entry)) return
                next = entry.next
            }
        } while (next > start)
    }

    private fun await(position: Long) = lock.withLock {
        while (!hasEnded && entries.end <= position) news.await()
        // A few files at a time would take the kernel longer than it takes to wait for some more.
        var rest = MOMENT
        while (!hasEnded && entries.end - position < ENOUGH && rest > 0) rest = news.awaitNanos(rest)
        failure?.let { if (entries.end <= position) throw it }
    }

    /**
     * Waits until [find] has an answer, or cannot get one anymore. The first [MANY] files are worth waiting for in any
     * case, but this waits for the others only until its [patience] is over.
     */
    fun await(name: String, patience: Long) = lock.withLock {
        questions++
        news.signalAll()
        var rest = patience
        while (isArriving && !has(name)) {
            val limit = if (count < MANY) Long.MAX_VALUE else rest
            if (limit <= 0) break
            rest -= limit - news.awaitNanos(limit)
        }
        questions--
    }

    private fun has(name: String) = if (name.isEmpty()) folder != null else entries.like(name) != null

    /**
     * What there is by this [name], or the folder itself if that is empty. Null if this does not say it, or not
     * anymore.
     */
    fun find(name: String): Found? = lock.withLock {
        asked = now()
        news.signalAll()
        if (!isCurrent) return null
        if (name.isEmpty()) return folder?.let { Found(it, time) }
        val entry = entries.like(name)
        when {
            // The server may find a file by several names, and this has only one of them.
            entry != null -> if (entry.name == name) Found(entry.attributes, time) else null
            isComplete -> Found(null, time)
            else -> null
        }
    }

    /** The attributes of the file with this [name], however old they are, or null if it is not here. */
    fun lastOf(name: String): Attributes? =
        lock.withLock { entries.like(name)?.takeIf { it.name == name }?.attributes }

    /** Whether nothing is missing. */
    val isComplete: Boolean get() = lock.withLock { hasEnded && failure == null }

    /** Whether this is still taken to be right. */
    val isCurrent: Boolean get() = lock.withLock { rest > 0 }

    /** Whether there is no need to ask for another one yet, also if this has failed. */
    val isNew: Boolean get() = lock.withLock { isArriving || isYoung }

    /** Whether a program would still have some time to read all of this before it is too old. */
    private val isYoung get() = now() - time < CURRENT && start.let { it == null || now() - it < NEW }

    /** A program wants to read all of this, and then has to close it. Returns false if it needs another one. */
    fun open(): Boolean = lock.withLock {
        if (!isYoung || isClosed || failure != null) return false
        readers++
        news.signalAll()
        true
    }

    /** A program does not need this anymore. If there is no other, nothing more has to come. */
    override fun close() = lock.withLock {
        readers--
        if (readers == 0 && !hasEnded) isClosed = true
        news.signalAll()
    }

    /** Waits for the end if a program reads this. */
    fun awaitEnd() = lock.withLock {
        while (!hasEnded && readers > 0) news.await()
    }

    companion object {
        /** How many files come even if nobody wants them. So many take about as long as one. */
        const val MANY = 1000

        /** For how long this is taken to be right after it has arrived, in nanoseconds. */
        private val CURRENT = Duration.ofSeconds(2).toNanos()

        /** For how long after the first file has come a program can start to read. */
        private val NEW = Duration.ofSeconds(1).toNanos()

        /** For how long after a question others can be expected, in nanoseconds. */
        private val SOON = Duration.ofMillis(100).toNanos()

        /** About as many bytes as the kernel takes at once. */
        private const val ENOUGH = 8 * 1024

        /** How long it is worth to wait for so many, in nanoseconds. */
        private val MOMENT = Duration.ofMillis(5).toNanos()
        private val DOTS = listOf(".", "..")
    }
}
