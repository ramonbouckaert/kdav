package io.bouckaert.kdav.storage.engine.operation

import io.bouckaert.kdav.storage.filesystem.Entry
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.util.WeakHashMap

/**
 * The files that are being read for clients. Files are overwritten in place, so what a reader gets after that would not
 * belong with what it already has. Everybody who uses a store has to share this.
 */
internal class OpenFiles {
    /** Weak, in case an application never closes one. */
    private val streams = WeakHashMap<Stream, Pair<Long, Long>>()

    /** What [reading] needs to know from before it looks at the file. */
    fun startOf(content: FileChannel): ByteBuffer = ByteBuffer.allocate(SAMPLE).also { content.read(it, 0) }.flip()

    /**
     * Returns [content], which is that of [file], as a stream that fails once the file is overwritten. Changes to the
     * file have to be held off from before it was opened until this returns.
     *
     * Other programs do not tell anybody. So the stream uses [look] to find out if they have changed the file, which is
     * null if it is not there anymore. The file must have had this [start] before it was as [file] says.
     */
    fun reading(file: Entry, content: FileChannel, start: ByteBuffer, look: () -> Entry?): InputStream =
        Stream(file, content, start, look).also { synchronized(streams) { streams[it] = file.file } }

    /** Has to be called before anything in [file] is overwritten, whichever of its paths that has. */
    fun overwriting(file: Entry) = synchronized(streams) {
        for ((stream, read) in streams) if (read == file.file) stream.isOverwritten = true
    }

    private inner class Stream(
        private var file: Entry,
        private val content: FileChannel,
        start: ByteBuffer,
        private val look: () -> Entry?,
    ) : FilterInputStream(Channels.newInputStream(content)) {
        @Volatile
        var isOverwritten = false

        /** The last bytes that were read, or at first the start of the file, and where they are in it. */
        private var sample = start
        private var sampleStart = 0L

        override fun read(): Int {
            val byte = ByteArray(1)
            return if (read(byte, 0, 1) < 0) -1 else byte[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = super.read(b, off, len)
            // Only afterwards is it certain that what was read is still the old content.
            if (isOverwritten || !hasSample()) throw IOException("The file was overwritten while it was being read")
            if (count > 0) {
                val size = minOf(count, SAMPLE)
                sample = ByteBuffer.wrap(b.copyOfRange(off + count - size, off + count))
                sampleStart = content.position() - size
            }
            return count
        }

        /**
         * Whether the file still has what was read last. If another program has changed it, that is all there is to go
         * by: it can also have added something, as to a log, or only have set the date.
         */
        private fun hasSample(): Boolean {
            val current = look() ?: return true // nobody can overwrite it by a path that it does not have
            if (current.size == file.size && current.modified == file.modified) return true
            if (current.size < file.size) return false
            file = current
            val now = ByteBuffer.allocate(sample.remaining())
            content.read(now, sampleStart)
            return now.flip() == sample
        }

        override fun close() {
            synchronized(streams) { streams -= this }
            super.close()
        }
    }

    private companion object {
        /** In bytes. */
        const val SAMPLE = 4096
    }
}
