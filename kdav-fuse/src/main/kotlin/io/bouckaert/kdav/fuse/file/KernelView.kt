package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes
import io.bouckaert.kdav.fuse.client.Status
import io.bouckaert.kdav.fuse.client.StatusException
import io.bouckaert.kdav.fuse.client.folderOf
import io.bouckaert.kdav.fuse.client.isIn
import java.time.Duration
import java.util.concurrent.CountDownLatch

/**
 * What the kernel has been told about files. It remembers that for a second, together with what it has read, and does
 * not always ask again when a file is opened. This only has the files that were used last.
 */
internal class KernelView(private val now: () -> Long = System::nanoTime) {
    private class Known {
        /** What was found last, unless we have changed the file since and do not know what it is now. */
        var found: Found? = null
        val attributes: Attributes? get() = found?.attributes

        /** When we got to know that. */
        var time = 0L

        /** Null if it was never known. We never make a folder of a file, or the other way around. */
        var isFolder: Boolean? = null

        /** Whether the kernel has these [attributes] too. */
        var isTold = false

        /** Whether they are what we have made of the file ourselves. */
        var isOurs = false

        /** When we have last changed the file, also if the server has said something since. */
        var changed: Long? = null

        /** When the kernel was last told to look for the file again, because it was about to open another version. */
        var refused: Long? = null

        /** The threads to which that was said. */
        val refusedTo = HashSet<Int>()

        /** Whether it has done that. */
        var isSoughtAgain = false
        var cached: String? = null

        /** How many bytes of that version the kernel has read. */
        var count = 0L
    }

    /** A file that is being opened, with the [attributes] that it has now. */
    class Opened(
        val attributes: Attributes,
        /** Whether the kernel knows the same. If not, it must not use what it knows. */
        val isTold: Boolean,
    )

    private val known = LastUsed<Known>(MAX_FILES)

    /** The numbers of our changes, by paths. A list of many files must not make us forget them. */
    private inner class Changes : LastUsed<Long>(MAX_FILES) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Long>): Boolean {
            val isForgotten = super.removeEldestEntry(eldest)
            if (isForgotten) forgotten = maxOf(forgotten, eldest.value)
            return isForgotten
        }
    }

    /** The last change of what is at a path, and of anything that is directly in the folder there. */
    private val changed = Changes()
    private val changedIn = Changes()

    /** What the server is being asked for, by paths. */
    private val asking = HashMap<String, CountDownLatch>()

    /** How often we have changed anything. */
    private var changes = 0L

    /** The last one of which we do not know anymore where it was. */
    private var forgotten = 0L

    /** Stands for this moment in [hasChanged]. */
    @get:Synchronized
    val change: Long get() = changes

    /**
     * Whether we may have changed what is at [path] since that [change]. Moving or deleting it counts too, and also if
     * that was a folder that it was in.
     */
    @Synchronized
    fun hasChanged(path: String, change: Long): Boolean = changes > change && (forgotten > change ||
        generateSequence(path, ::folderOf).takeWhile { it != "/" }.any { (changed[it] ?: 0) > change })

    /** Like [hasChanged], but if there is a folder at [path], changes of the files in it count too. */
    @Synchronized
    fun hasChangedIn(path: String, change: Long): Boolean =
        hasChanged(path, change) || (changedIn[path] ?: 0) > change

    /**
     * Whether we know anything about what is at [path] that can be newer than a list for which we asked at that
     * [change] and [time]: a change of our own, or something that the server has said later.
     */
    @Synchronized
    fun hasNews(path: String, change: Long, time: Long): Boolean = hasChangedIn(path, change) || hasNewer(path, time)

    private fun hasNewer(path: String, time: Long) = known[path]?.found?.let { it.time - time > 0 } == true

    private fun count(path: String) {
        changes++
        changed[path] = changes
        changedIn[folderOf(path)] = changes
    }

    /** The attributes of what is at [path], which [find] asks for unless that was done for the same system call. */
    fun find(path: String, find: () -> Found): Attributes = find(path, RECENT, find)

    /** Like the other one, but uses what we have made of the file for as long as [ours]. */
    private fun find(path: String, ours: Long, find: () -> Found): Attributes {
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

    /** What the server has said just now. Fails if that was nothing, and is null if nobody has asked. */
    @Synchronized
    private fun recent(path: String, ours: Long): Attributes? {
        val entry = known[path]
        // The kernel may have got it just now, but with a list for which we asked long before.
        val found = entry?.found?.takeIf { now() - it.time < if (entry.isOurs) ours else RECENT }
        return found?.attributesOf(path)
    }

    private fun Found.attributesOf(path: String) = attributes ?: throw StatusException(Status.NOT_FOUND, path)

    private fun ask(path: String, find: () -> Found): Attributes {
        repeat(TRIES) {
            val before = change
            val found = find()
            if (store(path, found, before)) return found.attributesOf(path)
        }
        return find().attributesOf(path)
    }

    /** Returns false if this may be how the file was before we have changed it, or before a newer answer. */
    @Synchronized
    private fun store(path: String, found: Found, before: Long): Boolean {
        if (hasChanged(path, before) || hasNewer(path, found.time)) return false
        known.getOrPut(path, ::Known).set(found)
        return true
    }

    private fun Known.set(next: Found?) {
        found = next
        time = now()
        if (next != null) isFolder = next.attributes?.isFolder
        isTold = false
        isOurs = false
    }

    private fun Known.isYounger(age: Long) = now() - time < age

    /**
     * The attributes of what is at [path] if they are less than a second old. The kernel relies on such attributes too,
     * and does not ask again before it changes something. Null does not mean that there is nothing.
     */
    @Synchronized
    fun known(path: String): Attributes? = known[path]?.takeIf { it.isYounger(KEPT) }?.attributes

    /** Whether we have changed the file at [path] less than a second ago, so that this is its date too. */
    @Synchronized
    fun isJustChanged(path: String): Boolean = known[path]?.changed?.let { now() - it < KEPT } == true

    /** Whether there is a folder at [path]. Unlike [known], this is also there if we have just changed a file. */
    @Synchronized
    fun isFolder(path: String): Boolean? = known[path]?.takeIf { it.isYounger(KEPT) }?.isFolder

    /** Like [find], for the kernel. It often asks for what we have just changed, but not at once. */
    fun tell(path: String, find: () -> Found): Attributes = find(path, OURS, find).also {
        setTold(path, it)
        synchronized(this) { known[path]?.isSoughtAgain = true }
    }

    /** The kernel has got what was [found] with the names in a folder, for which we asked at that [change]. */
    @Synchronized
    fun toldInList(path: String, found: Found, change: Long) {
        val isNewest = store(path, found, change)
        // If we have something newer, nobody knows which one the kernel uses.
        known[path]?.isTold = isNewest
    }

    /**
     * The kernel opens the file at [path], for which it uses the size that it knows. If we do not know which one that
     * is, this has it look for the file again. If we have changed the file, it is certainly another one. The thread
     * that opens it is the [caller], if that is not [UNKNOWN].
     */
    @Synchronized
    fun requireTold(path: String, caller: Int = UNKNOWN) {
        if (known[path]?.takeIf { it.isTold }?.attributes == null) refuseOnce(path, caller)
    }

    /**
     * Like [find], for a file that is being opened. If that is not what the kernel knows, it would use the old size. It
     * looks for the file again, and then opens it, if we say that it is [Failure.Stale]. What the kernel knows is also
     * there for [find].
     *
     * The kernel does that only once, and then the program would get the error. So if other programs go on to change
     * the file, it is opened nevertheless. For a program that only adds something to the file, the size does not
     * matter, so without [needsSize] this is no reason to fail.
     */
    fun checkOpened(
        path: String,
        needsSize: Boolean = true,
        caller: Int = UNKNOWN,
        find: (told: Attributes?) -> Found,
    ): Opened {
        val told = synchronized(this) { known[path]?.takeIf { it.isTold }?.attributes }
        val attributes = try {
            find(path) { find(told) }
        } catch (e: StatusException) {
            // To replace an open file, libfuse first moves it away. The kernel waits until the new one is there.
            if (e.status == Status.NOT_FOUND) refuse(path, caller)
            throw e
        }
        val isTold = told != null && told.size == attributes.size && told.modified == attributes.modified
        if (isTold) setTold(path, attributes) else if (needsSize) refuseOnce(path, caller)
        return Opened(attributes, isTold)
    }

    /**
     * Has the kernel look for the file at [path] again, unless it has just done that, for this program or another one.
     * It has not if it opens a file that has been replaced: it gets that with the name to which libfuse has moved it,
     * and then has to look for the first name.
     *
     * But it never looks if a program opens a file without its name, such as `/proc/self/fd/5`, or one that is mounted
     * alone, as in the sandbox where GNOME Files makes thumbnails. Then it only tries again at once, for the same
     * [caller], and that really wants this file.
     */
    @Synchronized
    private fun refuseOnce(path: String, caller: Int) {
        val entry = known[path]
        if (entry?.isRefused != true || !entry.isSoughtAgain && caller !in entry.refusedTo) refuse(path, caller)
    }

    private val Known.isRefused: Boolean get() = refused?.let { now() - it < REFUSED } == true

    @Synchronized
    private fun refuse(path: String, caller: Int): Nothing {
        val entry = known.getOrPut(path, ::Known)
        if (!entry.isRefused) entry.refusedTo.clear()
        if (caller != UNKNOWN) entry.refusedTo += caller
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
        count(path)
        val entry = known.getOrPut(path, ::Known)
        entry.set(attributes?.let { Found(it, now()) })
        entry.isOurs = true
        entry.changed = now()
    }

    /** We have moved or deleted what is at [path], and everything in it. */
    @Synchronized
    fun gone(path: String) {
        val last = known[path]
        known.keys.removeIf { it.isIn(path) }
        count(path)
        val entry = known.getOrPut(path, ::Known)
        // There can be another file at once, for which the kernel is already looking.
        entry.refused = last?.refused
        entry.isSoughtAgain = last?.isSoughtAgain == true
    }

    /** The version of the file at [path] that everything is from which the kernel still has. Null if it is unknown. */
    @Synchronized
    fun cached(path: String): String? = known[path]?.cached

    @Synchronized
    fun setCached(path: String, etag: String?) {
        val entry = known.getOrPut(path, ::Known)
        if (entry.cached != etag) entry.count = 0
        entry.cached = etag
    }

    /** The kernel has read so many more bytes of the version [etag], and keeps them. */
    @Synchronized
    fun hasRead(path: String, etag: String, count: Int) {
        known[path]?.takeIf { it.cached == etag }?.let { it.count += count }
    }

    /**
     * Whether the kernel has all of the file at [path] if that still has these [attributes], as far as we know. Then a
     * program needs nothing from the server. The kernel does not say if it forgets a part, but it rarely does that.
     */
    @Synchronized
    fun hasAll(path: String, attributes: Attributes): Boolean {
        val entry = known[path]?.takeIf { attributes.etag != null && it.cached == attributes.etag }
        return entry != null && attributes.size in 1..entry.count
    }

    companion object {
        /** Stands for a thread that Linux does not tell us, because it is in a container. */
        const val UNKNOWN = 0
        private const val MAX_FILES = 4096
        private const val TRIES = 2

        /** For how long the answer to one question is that to the next one too, because one program asks both. */
        private val RECENT = Duration.ofMillis(20).toNanos()

        /** For how long the kernel gets what we have made of a file, before the server is asked. */
        private val OURS = Duration.ofMillis(500).toNanos()

        /** How long it can take until the kernel has looked for a file again and opens it. */
        private val REFUSED = Duration.ofSeconds(3).toNanos()

        /** For how long the kernel does not ask again. */
        private val KEPT = Duration.ofSeconds(1).toNanos()
    }
}
