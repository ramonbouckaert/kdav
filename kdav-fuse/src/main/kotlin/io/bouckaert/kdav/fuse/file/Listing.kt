package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CancellationException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * What is in the folder at [path]. One thread adds that while it arrives, and programs get what is there by then.
 *
 * The kernel asks for it in parts, and there can be any number of files, so this has them in as few bytes as possible.
 * These are in pieces, because a single array would need three times as much memory whenever it has to grow. The
 * position of a file is where it starts, as if all pieces were full.
 */
internal class Listing(
    val path: String = "/",
    /** What [KernelView.change] was before the server was asked for this. */
    val change: Long = 0,
    private val now: () -> Long = System::nanoTime,
) : AutoCloseable {
    /** A file, a folder or a link. */
    class Entry(
        val name: String,
        /** Without an ETag. For a link, they do not say where it leads. */
        val attributes: Attributes,
        /** Whether this has just arrived. After that, it can be wrong, because files can change at any time. */
        val isRecent: Boolean,
        /** The position after this. */
        val next: Long,
    )

    /** Some files, of which the first one is at the position [start]. */
    private class Piece(val start: Long) : ByteArrayOutputStream() {
        val output = DataOutputStream(this)

        /** The position after the last file. A piece with a file that is too long for any has more than it should. */
        val end: Long get() = start + size()

        fun hasRoomFor(name: ByteArray) = count == 0 || count + FIXED + name.size <= PIECE

        /** What there is by now from [position] on. This stays right when something is added. */
        fun from(position: Long): ByteBuffer {
            val offset = maxOf(position - start, 0).toInt()
            return ByteBuffer.wrap(buf, offset, count - offset)
        }
    }

    /** When the server was asked. */
    val time = now()
    private val lock = ReentrantLock()

    /** That there is something new, or that nothing comes anymore. */
    private val news = lock.newCondition()
    private val pieces = mutableListOf(Piece(0))
    private var isDone = false
    private var isClosed = false

    /** Why the rest is missing. */
    private var failure: Throwable? = null

    /** How many files there are by now. */
    @Volatile
    var count = 0
        private set

    /** Adds everything that [read] finds, until it returns or fails. */
    fun fill(read: (found: (name: String, attributes: Attributes) -> Unit) -> Unit) {
        val failure = try {
            read { name, attributes ->
                addDots()
                add(name, attributes)
            }
            addDots()
            null
        } catch (e: Throwable) { // whatever it is, because programs would wait forever
            e
        }
        lock.withLock {
            isDone = true
            this.failure = failure
            news.signalAll()
        }
    }

    /**
     * Adds the two names that every folder has: for itself, and for the one that it is in. A program that gets them
     * believes that there is such a folder, so the server has to say that first.
     */
    private fun addDots() {
        if (count > 0) return
        add(".", Attributes(isFolder = true))
        add("..", Attributes(isFolder = true))
    }

    private fun add(name: String, attributes: Attributes) = lock.withLock {
        if (isClosed) throw CancellationException("Nobody needs the rest of $path")
        val bytes = name.toByteArray()
        if (!pieces.last().hasRoomFor(bytes)) pieces += Piece(pieces.size * PIECE)
        pieces.last().output.write(bytes, attributes)
        count++
        news.signalAll()
    }

    private fun DataOutputStream.write(name: ByteArray, attributes: Attributes) {
        val kind = if (attributes.isFolder) FOLDER else if (attributes.target != null) LINK else 0
        writeByte(kind or if (attributes.isExecutable) EXECUTABLE else 0)
        writeInt(Duration.ofNanos(now() - time).toMillis().toInt())
        writeLong(attributes.size)
        writeLong(attributes.modified.epochSecond)
        writeInt(attributes.modified.nano)
        writeInt(name.size)
        write(name)
    }

    /**
     * Calls [take] with everything that is there from [position] on, for as long as that returns true. If there is
     * nothing yet, this waits. If the rest has been lost, this fails, but only when nothing is left.
     */
    fun forEachFrom(position: Long, take: (Entry) -> Boolean) {
        await(position)
        var next = position
        while (true) {
            val (piece, content) = lock.withLock { pieceAt(next)?.let { it to it.from(next) } } ?: return
            while (content.hasRemaining()) {
                val entry = content.readEntry(piece)
                if (!take(entry)) return
                next = entry.next
            }
        }
    }

    private fun await(position: Long) = lock.withLock {
        while (!isDone && pieceAt(position) == null) news.await()
        // A few files at a time would take the kernel longer than it takes to wait for some more.
        var rest = MOMENT
        while (!isDone && pieces.last().end - position < ENOUGH && rest > 0) rest = news.awaitNanos(rest)
        failure?.let { if (pieceAt(position) == null) throw it }
    }

    /** The piece that has what is at [position], which can be the start of the next one. Null if there is nothing. */
    private fun pieceAt(position: Long): Piece? {
        val first = minOf(position / PIECE, pieces.size.toLong()).toInt()
        return pieces.subList(first, pieces.size).find { it.end > position }
    }

    private fun ByteBuffer.readEntry(piece: Piece): Entry {
        val kind = get().toInt()
        val arrival = Duration.ofMillis(int.toLong()).toNanos()
        val attributes = Attributes(
            isFolder = kind and FOLDER != 0,
            target = "".takeIf { kind and LINK != 0 },
            size = long,
            modified = Instant.ofEpochSecond(long, int.toLong()),
            isExecutable = kind and EXECUTABLE != 0,
        )
        val name = ByteArray(int).also { get(it) }.decodeToString()
        val next = piece.start + minOf(position().toLong(), PIECE)
        return Entry(name, attributes, isRecent = now() - time - arrival < CURRENT, next)
    }

    /** Waits until nothing arrives anymore, or nobody needs it. */
    fun awaitEnd() = lock.withLock {
        while (!isDone && !isClosed) news.await()
    }

    /** Nobody needs the rest. */
    override fun close() = lock.withLock {
        isClosed = true
        news.signalAll()
    }

    private companion object {
        const val FOLDER = 1
        const val LINK = 2
        const val EXECUTABLE = 4

        /** How large a piece can be, in bytes. */
        const val PIECE = 64L * 1024

        /** How many of them a file has without its name. */
        const val FIXED = 29

        /** About as many as the kernel takes at once. */
        const val ENOUGH = 8 * 1024

        /** How long it is worth to wait for so many, in nanoseconds. */
        val MOMENT = Duration.ofMillis(5).toNanos()

        /** For how long what has arrived is taken to be true. */
        val CURRENT = Duration.ofSeconds(2).toNanos()
    }
}
