package io.bouckaert.kdav.storage.engine.operation

import io.bouckaert.kdav.storage.filesystem.Entry
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.WeakHashMap

/**
 * The files that are being read for clients. Files are overwritten in place, so what a reader gets after that would not
 * belong with what it already has. Everybody who uses a store has to share this.
 */
internal class OpenFiles {
    /** Weak, because a request that is cancelled at the wrong moment never gets its stream, and so cannot close it. */
    private val streams = WeakHashMap<Stream, Pair<Long, Long>>()

    /**
     * Returns [content], which is that of [file], as a stream that fails once the file is overwritten. Changes to the
     * file have to be held off from before it was opened until this returns.
     */
    fun reading(file: Entry, content: InputStream): InputStream =
        Stream(content).also { synchronized(streams) { streams[it] = file.file } }

    /** Has to be called before anything in [file] is overwritten, whichever of its paths that has. */
    fun overwriting(file: Entry) = synchronized(streams) {
        for ((stream, read) in streams) if (read == file.file) stream.isOverwritten = true
    }

    private inner class Stream(content: InputStream) : FilterInputStream(content) {
        @Volatile
        var isOverwritten = false

        override fun read(): Int = checked(super.read())

        override fun read(b: ByteArray, off: Int, len: Int): Int = checked(super.read(b, off, len))

        /** Only afterwards is it certain that what was [read] is still the old content. */
        private fun checked(read: Int): Int {
            if (isOverwritten) throw IOException("The file was overwritten while it was being read")
            return read
        }

        override fun close() {
            synchronized(streams) { streams -= this }
            super.close()
        }
    }
}
