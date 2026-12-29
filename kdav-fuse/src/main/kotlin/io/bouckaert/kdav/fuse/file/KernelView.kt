package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes
import io.bouckaert.kdav.fuse.client.Status
import io.bouckaert.kdav.fuse.client.StatusException
import java.time.Duration
import java.util.concurrent.CountDownLatch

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

        /** Whether they are from the list for the kernel, which has neither ETags nor where links lead. */
        var isFromList = false

        /** Whether they are what we have made of the file ourselves. */
        var isOurs = false

        /** When the kernel was last told to look for the file again, because it was about to open another version. */
        var refused: Long? = null

        /** Whether it has done that. */
        var isSoughtAgain = false

        /** The number of our last change to the file. */
        var change = 0L
        var cached: String? = null
    }

    /** A file that is being opened, with the [attributes] that it has now. */
    class Opened(
        val attributes: Attributes,
        /** Whether the kernel knows the same. If not, it must not use what it knows. */
        val isTold: Boolean,
    )

    private val known = object : LastUsed<Known>(MAX_FILES) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Known>): Boolean {
            val isForgotten = super.removeEldestEntry(eldest)
            if (isForgotten) forgotten = maxOf(forgotten, eldest.value.change)
            return isForgotten
        }
    }

    /** What the server is being asked for, by paths. */
    private val asking = HashMap<String, CountDownLatch>()

    /** How often we have changed anything. */
    private var changes = 0L

    /** The last of these that was of a file which is not here anymore. */
    private var forgotten = 0L

    /** Stands for this moment in [hasChanged]. */
    @get:Synchronized
    val change: Long get() = changes

    /**
     * Whether we may have changed what is at [path] since that [change]. Moving or deleting it counts too, and also if
     * that was a folder that it was in.
     */
    @Synchronized
    fun hasChanged(path: String, change: Long): Boolean = forgotten > change ||
        generateSequence(path, ::folderOf).takeWhile { it != "/" }.any { (known[it]?.change ?: 0) > change }

    /** Like [hasChanged], for anything in the [folder]. */
    @Synchronized
    fun hasChangedIn(folder: String, change: Long): Boolean =
        hasChanged(folder, change) || known.any { (path, entry) -> entry.change > change && path.isIn(folder) }

    /** The attributes of what is at [path], which [find] asks for unless that was done for the same system call. */
    fun find(path: String, find: () -> Attributes): Attributes = find(path, RECENT, find)

    /** Like the other one, but uses what we have made of the file for as long as [ours]. */
    private fun find(path: String, ours: Long, find: () -> Attributes): Attributes {
        val asked = CountDownLatch(1)
        val other = synchronized(this) {
            recent(path, ours)?.let { return it }
            asking.putIfAbsent(path, asked)
        }
        if (other != null) {
            // Programs can ask for the same file in several threads.
            other.await()
            return recent(path, ours) ?: ask(path, find)
        }
        try {
            return ask(path, find)
        } finally {
            synchronized(this) { asking.remove(path) }
            asked.countDown()
        }
    }

    /** What was found just now. Fails if that was nothing, and is null if nobody has asked. */
    @Synchronized
    private fun recent(path: String, ours: Long): Attributes? {
        val entry = known[path]?.takeIf { it.isYounger(if (it.isOurs) ours else RECENT) } ?: return null
        entry.missing?.let { throw it }
        return entry.attributes?.takeUnless { entry.isFromList }
    }

    private fun ask(path: String, find: () -> Attributes): Attributes {
        repeat(TRIES) {
            val before = synchronized(this) { changes }
            val attributes = try {
                find()
            } catch (e: StatusException) {
                if (e.status == Status.NOT_FOUND) store(path, null, before, missing = e)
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
        entry.isFromList = found != null && found.isFile && found.etag == null
        return true
    }

    private fun Known.set(next: Attributes?) {
        attributes = next
        missing = null
        time = now()
        isTold = false
        isFromList = false
        isOurs = false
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

    /** Like [find], for the kernel. It often asks for what we have just changed, but not at once. */
    fun tell(path: String, find: () -> Attributes): Attributes = find(path, OURS, find).also {
        setTold(path, it)
        synchronized(this) { known[path]?.isSoughtAgain = true }
    }

    /** The kernel has got these [attributes] with the names in a folder, for which we asked at that [change]. */
    @Synchronized
    fun toldInList(path: String, attributes: Attributes, change: Long) {
        val entry = known.getOrPut(path, ::Known)
        // The answer to a question about the file itself has more, and is as good for as long as it is used.
        if (entry.change > change || entry.isTold && !entry.isFromList && entry.isYounger(RECENT)) return
        entry.set(attributes)
        entry.isTold = true
        entry.isFromList = true
        entry.isFolder = attributes.isFolder
    }

    /**
     * Like [find], for a file that is being opened. If that is not what the kernel knows, it would use the old size. It
     * looks for the file again, and then opens it, if we say that it is [Failure.Stale]. If we have changed the file,
     * that is certain without asking. What the kernel knows is also there for [find].
     *
     * The kernel does that only once, and then the program would get the error. So if other programs go on to change
     * the file, it is opened nevertheless. For a program that only adds something to the file, the size does not
     * matter, so without [needsSize] this is no reason to fail.
     */
    fun checkOpened(path: String, needsSize: Boolean = true, find: (told: Attributes?) -> Attributes): Opened {
        val told = synchronized(this) { known[path]?.takeIf { it.isTold }?.attributes }
        if (told == null && needsSize) refuseOnce(path)
        val attributes = try {
            find(path) { find(told) }
        } catch (e: StatusException) {
            // To replace an open file, libfuse first moves it away. The kernel waits until the new one is there.
            if (e.status == Status.NOT_FOUND) refuse(path)
            throw e
        }
        val isTold = told != null && told.size == attributes.size && told.modified == attributes.modified
        if (isTold) setTold(path, attributes) else if (needsSize) refuseOnce(path)
        return Opened(attributes, isTold)
    }

    /**
     * Has the kernel look for the file at [path] again, unless it has just done that, for this program or another one.
     * It has not if it opens a file that has been replaced: it gets that with the name to which libfuse has moved it,
     * and then has to look for the first name.
     */
    @Synchronized
    private fun refuseOnce(path: String) {
        val entry = known[path]
        val refused = entry?.refused
        if (refused == null || !entry.isSoughtAgain || now() - refused >= REFUSED) refuse(path)
    }

    @Synchronized
    private fun refuse(path: String): Nothing {
        val entry = known.getOrPut(path, ::Known)
        entry.refused = now()
        entry.isSoughtAgain = false
        throw FileException(Failure.Stale)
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
        entry.isOurs = true
        if (attributes != null) entry.isFolder = attributes.isFolder
    }

    /** We have moved or deleted what is at [path], and everything in it. */
    @Synchronized
    fun gone(path: String) {
        val last = known[path]
        known.keys.removeIf { it.isIn(path) }
        val entry = known.getOrPut(path, ::Known)
        entry.change = ++changes
        // There can be another file at once, for which the kernel is already looking.
        entry.refused = last?.refused
        entry.isSoughtAgain = last?.isSoughtAgain == true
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

        /** For how long the answer to one question is that to the next one too, because one program asks both. */
        val RECENT = Duration.ofMillis(20).toNanos()

        /** For how long the kernel gets what we have made of a file, before the server is asked. */
        val OURS = Duration.ofMillis(500).toNanos()

        /** How long it can take until the kernel has looked for a file again and opens it. */
        val REFUSED = Duration.ofSeconds(3).toNanos()

        /** For how long the kernel does not ask again. */
        val KEPT = Duration.ofSeconds(1).toNanos()
    }
}

/** The path of the folder that has what is at [path]. */
internal fun folderOf(path: String): String = path.substringBeforeLast('/').ifEmpty { "/" }

/** The name of what is at [path], in the folder that has it. */
internal fun nameOf(path: String): String = path.substringAfterLast('/')

/** The path of what has this [name] in the [folder]. */
internal fun pathIn(folder: String, name: String): String = folder.trimEnd('/') + "/" + name

/** Whether this path is [folder] or anything in it. */
internal fun String.isIn(folder: String): Boolean = this == folder || startsWith(pathIn(folder, ""))
