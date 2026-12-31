package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes
import io.bouckaert.kdav.fuse.client.PausedException
import io.bouckaert.kdav.fuse.client.Place
import io.bouckaert.kdav.fuse.client.Status
import io.bouckaert.kdav.fuse.client.StatusException
import io.bouckaert.kdav.fuse.client.Version
import io.bouckaert.kdav.fuse.client.WebDavClient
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
        private set

    /** The attributes of that version, which they also have in them. Null if we do not know all of them. */
    @Volatile
    private var attributes: Attributes? = null

    /** What has been written but not sent, and where it goes. */
    @Volatile
    private var unsent: ByteBuffer? = null
    private var place: Place = Place.End

    /** Why something that was written is lost, until a program is told. */
    private var failure: Throwable? = null

    /** Whether the server does not know yet what programs here have written. This does not wait for what is sent. */
    val hasUnsent: Boolean get() = unsent != null

    /** Whether a program is still reading another version than [current]. */
    fun hasReaderOfOther(current: String?): Boolean = handles.any { it.version != null && it.version != current }

    /** A program has opened the file. It had these [attributes], if they are known, when we asked at that [change]. */
    fun add(handle: Handle, attributes: Attributes?, change: Long) {
        handles += handle
        // If we have changed the file since, this program may have missed that, and has to read what there is now.
        synchronized(handles) {
            if (!kernel.hasChanged(path, change)) attributes?.let(::know)
            else if (handle.version != null) handle.isDirect = true
        }
    }

    /** The server has just said that these are the [attributes] of the file. This does not wait for what is sent. */
    fun know(attributes: Attributes) {
        if (attributes.etag == null) return
        this.attributes = attributes
        etag = attributes.etag
    }

    @Synchronized
    fun write(content: ByteBuffer, at: Place) {
        report()
        val started = unsent
        // Nothing is split, because what programs add to the end of a file has to stay together.
        if (started != null && (at != next(started) || started.remaining() < content.remaining())) settle()
        val block = unsent ?: start(at, content.remaining())
        block.put(content)
        if (!block.hasRemaining()) settleLate()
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
        settleSoon()
        return block
    }

    private fun settleSoon() {
        timer.schedule(::settleLate, DELAY, TimeUnit.MILLISECONDS)
    }

    /**
     * Sends what has been written. If that fails, the next program that writes to the file or closes it is told. While
     * this computer is going to sleep, nothing is lost, but this fails because it is still here.
     */
    @Synchronized
    fun settle() = sendUnsent()

    /** Like [settle], if no program needs that now. */
    @Synchronized
    private fun settleLate() = try {
        settle()
    } catch (_: PausedException) {
        settleSoon()
    }

    /** Like [settle]. If the server can do both at once, the file is then from the time [modified]. */
    private fun sendUnsent(modified: Instant? = null) {
        val block = unsent ?: return
        try {
            send(block.duplicate().flip(), modified)
        } catch (e: PausedException) {
            throw e
        } catch (e: Throwable) { // also if there is no memory, because the timer would tell nobody
            failure = e
        }
        forgetUnsent()
    }

    /** No program has the file open anymore. If anything is still here, the last one was told that it is lost. */
    @Synchronized
    fun forgetUnsent() {
        unsent?.let { if (it.isDirect) blocks.giveBack(it) }
        unsent = null
    }

    /** Sends what has been written, and fails if anything is lost, or still here. */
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

    private fun send(content: ByteBuffer, modified: Instant?) {
        val memory = blocks.take() // to compress it
        try {
            send(content, memory, modified)
        } finally {
            memory?.let(blocks::giveBack)
        }
    }

    private fun send(content: ByteBuffer, memory: ByteBuffer?, modified: Instant?) {
        // If the file is still the version that we know, we know what the next one has, too. Programs that read it can
        // then go on, also if this adds something to the end.
        val start = place
        val known = etag
        val count = content.remaining()
        val next = try {
            client.write(path, place, content, known, memory, modified)
        } catch (e: StatusException) {
            if (e.status != Status.CONDITION_FAILED || known == null) throw e
            return changed(client.write(path, place, content, null, memory).etag, from = null, now = null)
        }
        changed(next, from = known) { if (start is Place.At) maxOf(it, start.offset + count) else it + count }
    }

    /** Leaves only the first [size] bytes, or adds zeros until there are so many. */
    @Synchronized
    fun resize(size: Long) {
        flush()
        if (size == 0L) {
            val before = kernel.known(path)
            val cleared = client.clear(path)
            changed(cleared.etag, from = etag, now = before?.let { cleared.copy(isExecutable = it.isExecutable) })
            return kernel.setCached(path, etag)
        }
        val current = client.find(path)
        val version = current.etag ?: throw FileException(Failure.InvalidArgument)
        if (size == current.size) return
        val next = if (size > current.size) client.write(path, Place.At(size - 1), ByteBuffer.allocate(1), version)
        else client.shorten(path, size, version)
        attributes = current
        changed(next, from = version) { size }
    }

    @Synchronized
    fun setModified(time: Instant) {
        // Programs like cp do this right after they have written the last part.
        val hasWritten = unsent != null
        sendUnsent(modified = time)
        if (hasWritten && attributes?.modified == time) return
        val known = attributes?.etag
        val next = try {
            known?.let { client.setModified(path, time, it) }
        } catch (e: StatusException) {
            if (e.status != Status.CONDITION_FAILED) throw e
            null
        }
        if (next?.etag != null && next.modified != null) return changed(next, from = known) { it }
        if (next == null) client.setModified(path, time)
        // This makes another version, but an old server does not say which.
        val current = client.find(path)
        changed(current.etag, from = known.takeIf { next != null }, now = current)
    }

    @Synchronized
    fun setExecutable(isExecutable: Boolean) {
        settle()
        val version = client.setExecutable(path, isExecutable)
        // This makes no other version. So if it is still the one that we know, nothing else is different.
        attributes = attributes?.takeIf { it.etag == version.etag }?.copy(isExecutable = isExecutable)
        kernel.changed(path, attributes)
    }

    /**
     * Like the other one, where the server says what is [next]. The file had a size, from which [size] makes the new
     * one. Programs mostly look at what they have just changed, and this way it need not be asked for.
     */
    private fun changed(next: Version, from: String?, size: (before: Long) -> Long) {
        val before = attributes?.takeIf { from != null && it.etag == from }
        val now = if (before == null || next.etag == null || next.modified == null) null
        else before.copy(size = size(before.size), modified = next.modified, etag = next.etag)
        changed(next.etag, from, now)
    }

    /**
     * We have changed the file, and this is the [next] version. Apart from that change, it is the same as the version
     * [from]. That is null if somebody else can have changed it too. Its attributes are those [now], if we know them.
     */
    private fun changed(next: String?, from: String?, now: Attributes?) {
        kernel.setCached(path, if (from != null && from == kernel.cached(path)) next else null)
        synchronized(handles) {
            kernel.changed(path, now)
            attributes = now
            etag = next
        }
        // Whoever is not among these yet sees that there was a change.
        for (handle in handles) handle.changed(next, from)
    }

    /** A program has read something of the version [now], where the last one known was [before]. */
    @Synchronized
    fun found(now: String?, before: String?) {
        if (now == before || etag != before) return
        etag = now
        attributes = null
        kernel.setCached(path, null)
    }

    private companion object {
        /** In milliseconds. Until then, only programs on this computer can see what was written. */
        const val DELAY = 1000L

        /** In bytes, for when all [Blocks] are in use. */
        const val SMALL_BLOCK = 64 shl 10
    }
}
