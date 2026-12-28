package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Place
import io.bouckaert.kdav.fuse.client.StatusException
import io.bouckaert.kdav.fuse.client.WebDavClient
import java.io.IOException
import java.nio.ByteBuffer
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * A file that at least one program here has open, or that is being changed.
 *
 * What a program writes is not sent at once, but together with what it writes after that. Whoever asks for anything
 * that depends on it has to call [settle] first.
 */
internal class OpenFile(
    @Volatile var path: String,
    private val client: WebDavClient,
    private val kernel: KernelView,
    private val blocks: Blocks,
    private val timer: ScheduledExecutorService,
) {
    val handles = CopyOnWriteArrayList<Handle>()

    /** The last version that is known. */
    @Volatile
    var etag: String? = null

    /** What has been written but not sent, and where it goes. */
    private var unsent: ByteBuffer? = null
    private var place: Place = Place.End

    /** Why something that was written is lost, until a program is told. */
    private var failure: IOException? = null

    /** Whether a program is still reading another version than [current]. */
    fun hasReaderOfOther(current: String?): Boolean = handles.any { it.version != null && it.version != current }

    @Synchronized
    fun write(content: ByteBuffer, at: Place) {
        report()
        val started = unsent
        // Nothing is split, because what programs add to the end of a file has to stay together.
        if (started != null && (at != next(started) || started.remaining() < content.remaining())) settle()
        val block = unsent ?: start(at, content.remaining())
        block.put(content)
        if (!block.hasRemaining()) settle()
        report()
    }

    /** Where something has to be written to be sent together with what is in [block]. */
    private fun next(block: ByteBuffer): Place = when (val start = place) {
        is Place.At -> Place.At(start.offset + block.position())
        is Place.End -> start
    }

    private fun start(at: Place, size: Int): ByteBuffer {
        val block = (if (size <= Blocks.SIZE) blocks.take() else null) ?: ByteBuffer.allocate(maxOf(size, SMALL_BLOCK))
        unsent = block
        place = at
        timer.schedule(::settle, DELAY, TimeUnit.MILLISECONDS)
        return block
    }

    /** Sends what has been written. If that fails, the next program that writes to the file or closes it is told. */
    @Synchronized
    fun settle() {
        val block = unsent ?: return
        unsent = null
        try {
            send(block.flip())
        } catch (e: IOException) {
            failure = e
        } finally {
            if (block.isDirect) blocks.giveBack(block)
        }
    }

    /** Sends what has been written, and fails if anything is lost. */
    @Synchronized
    fun flush() {
        settle()
        report()
    }

    private fun report() {
        val lost = failure ?: return
        failure = null
        throw lost
    }

    private fun send(content: ByteBuffer) {
        val memory = blocks.take() // to compress it
        try {
            send(content, memory)
        } finally {
            memory?.let(blocks::giveBack)
        }
    }

    private fun send(content: ByteBuffer, memory: ByteBuffer?) {
        // If the file is still the version that we know, we know what the next one has, too.
        val known = etag.takeIf { place is Place.At }
        val next = try {
            client.write(path, place, content, known, memory)
        } catch (e: StatusException) {
            if (e.status != CHANGED || known == null) throw e
            return changed(client.write(path, place, content, null, memory), from = null)
        }
        changed(next, from = known)
    }

    /** Leaves only the first [size] bytes, or adds zeros until there are so many. */
    @Synchronized
    fun resize(size: Long) {
        flush()
        if (size == 0L) {
            val before = kernel.known(path)
            val cleared = client.clear(path)
            changed(cleared.etag, from = etag)
            // Programs mostly look at what they have just opened, and this way it need not be asked for.
            if (before != null) kernel.changed(path, cleared.copy(isExecutable = before.isExecutable))
            return kernel.setCached(path, etag)
        }
        val current = client.find(path)
        val version = current.etag ?: throw FileException(Failure.InvalidArgument)
        if (size > current.size) {
            changed(client.write(path, Place.At(size - 1), ByteBuffer.allocate(1), version), from = version)
        } else if (size < current.size) {
            changed(client.shorten(path, size, version), from = version)
        }
    }

    @Synchronized
    fun setModified(time: Instant) {
        settle()
        client.setModified(path, time)
        // This makes another version, but the server does not say which.
        val attributes = client.find(path)
        changed(attributes.etag, from = etag)
        kernel.changed(path, attributes)
    }

    /**
     * We have changed the file, and this is the [next] version. Apart from that change, it is the same as the version
     * [from]. That is null if somebody else can have changed it too.
     */
    private fun changed(next: String?, from: String?) {
        for (handle in handles) handle.changed(next, from)
        kernel.setCached(path, if (from != null && from == kernel.cached(path)) next else null)
        kernel.changed(path)
        etag = next
    }

    /** A program has read something of the version [now], where the last one known was [before]. */
    @Synchronized
    fun found(now: String?, before: String?) {
        if (now == before || etag != before) return
        etag = now
        kernel.setCached(path, null)
    }

    private companion object {
        /** In milliseconds. Until then, only programs on this computer can see what was written. */
        const val DELAY = 1000L

        /** In bytes, for when all [Blocks] are in use. */
        const val SMALL_BLOCK = 64 shl 10
        const val CHANGED = 412
    }
}
