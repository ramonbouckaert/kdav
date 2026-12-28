package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes
import io.bouckaert.kdav.fuse.client.StatusException
import java.time.Duration

/**
 * What the kernel has been told about files. It remembers that for a second, together with what it has read, and does
 * not always ask again when a file is opened. This only has the files that were used last.
 */
internal class KernelView(private val now: () -> Long = System::nanoTime) {
    private class Known {
        /** What was found last, unless we have changed the file since. */
        var attributes: Attributes? = null

        /** What the server has said if there was nothing. */
        var missing: StatusException? = null

        /** Null if it was never known. We never make a folder of a file, or the other way around. */
        var isFolder: Boolean? = null
        var time = 0L

        /** Whether the kernel has these [attributes] too. */
        var isTold = false

        /** The number of our last change to the file. */
        var change = 0L
        var cached: String? = null
    }

    private val known = object : LinkedHashMap<String, Known>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Known>) = size > MAX_FILES
    }

    /** How often we have changed anything. */
    private var changes = 0L

    /** The attributes of what is at [path], which [find] asks for unless that was done for the same system call. */
    fun find(path: String, find: () -> Attributes): Attributes {
        synchronized(this) {
            known[path]?.takeIf { it.isYounger(RECENT) }?.let { entry ->
                entry.missing?.let { throw it }
                entry.attributes?.let { return it }
            }
        }
        repeat(TRIES) {
            val before = synchronized(this) { changes }
            val attributes = try {
                find()
            } catch (e: StatusException) {
                if (e.status == NOT_FOUND) store(path, null, before, missing = e)
                throw e
            }
            // If we have changed the file in the meantime, this may be how it was before.
            if (store(path, attributes, before)) return attributes
        }
        return find()
    }

    @Synchronized
    private fun store(path: String, found: Attributes?, before: Long, missing: StatusException? = null): Boolean {
        val entry = known.getOrPut(path, ::Known)
        if (entry.change > before) return false
        entry.set(found)
        entry.missing = missing
        entry.isFolder = found?.isFolder
        return true
    }

    private fun Known.set(next: Attributes?) {
        attributes = next
        missing = null
        time = now()
        isTold = false
    }

    private fun Known.isYounger(age: Long) = now() - time < age

    /**
     * The attributes of what is at [path] if they are less than a second old. The kernel relies on such attributes too,
     * and does not ask again before it changes something. Null does not mean that there is nothing.
     */
    @Synchronized
    fun known(path: String): Attributes? = known[path]?.takeIf { it.isYounger(KEPT) }?.attributes

    /** Whether there is a folder at [path]. Unlike [known], this is also there if we have just changed a file. */
    @Synchronized
    fun isFolder(path: String): Boolean? = known[path]?.takeIf { it.isYounger(KEPT) }?.isFolder

    /** Like [find], for the kernel. */
    fun tell(path: String, find: () -> Attributes): Attributes = find(path, find).also { setTold(path, it) }

    /**
     * Like [find], for a file that is being opened. If that is not what the kernel knows, it would use the old size. It
     * looks for the file again, and then opens it, if we say that it is [Failure.Stale]. If we have changed the file,
     * that is certain without asking.
     */
    fun checkOpened(path: String, find: () -> Attributes): Attributes {
        val told = synchronized(this) { known[path]?.takeIf { it.isTold }?.attributes }
            ?: throw FileException(Failure.Stale)
        val attributes = find(path, find)
        if (told.size != attributes.size || told.modified != attributes.modified) throw FileException(Failure.Stale)
        setTold(path, attributes)
        return attributes
    }

    @Synchronized
    private fun setTold(path: String, attributes: Attributes) {
        known[path]?.let { if (it.attributes === attributes) it.isTold = true }
    }

    /** Whether the kernel has been told that the file at [path] has at least this [size]. */
    @Synchronized
    fun hasSize(path: String, size: Long): Boolean {
        val told = known[path]?.takeIf { it.isTold }?.attributes
        return told != null && told.size >= size
    }

    /** We have changed the file at [path]. It now has these [attributes], or null if we do not know them. */
    @Synchronized
    fun changed(path: String, attributes: Attributes? = null) {
        val entry = known.getOrPut(path, ::Known)
        entry.change = ++changes
        entry.set(attributes)
        if (attributes != null) entry.isFolder = attributes.isFolder
    }

    /** We have moved or deleted what is at [path], and everything in it. */
    @Synchronized
    fun gone(path: String) {
        known.keys.removeIf { it.isIn(path) }
    }

    /** The version of the file at [path] that everything is from which the kernel still has. Null if it is unknown. */
    @Synchronized
    fun cached(path: String): String? = known[path]?.cached

    @Synchronized
    fun setCached(path: String, etag: String?) {
        known.getOrPut(path, ::Known).cached = etag
    }

    private companion object {
        const val MAX_FILES = 4096
        const val TRIES = 2
        const val NOT_FOUND = 404

        /** For how long the answer to one question is that to the next one too, because one program asks both. */
        val RECENT = Duration.ofMillis(20).toNanos()

        /** For how long the kernel does not ask again. */
        val KEPT = Duration.ofSeconds(1).toNanos()
    }
}

/** Whether this path is [folder] or anything in it. */
internal fun String.isIn(folder: String): Boolean = this == folder || startsWith("$folder/")
