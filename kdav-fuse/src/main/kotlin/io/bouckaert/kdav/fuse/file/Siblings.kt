package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes
import io.bouckaert.kdav.fuse.client.StatusException
import io.bouckaert.kdav.fuse.client.WebDavClient
import java.io.IOException
import java.text.Normalizer
import java.time.Duration

/**
 * Answers questions about files that are in the same folder with one list of that. Programs often use many files of a
 * folder, or make many in it. The kernel asks for each of them, also whether it is there before it is made, and would
 * have to wait for the server each time. It also asks again for what it has just got with the list of a folder: after
 * a second, which a program can need for a large folder, and if a program may not execute a file but wants to know.
 *
 * For a small folder, a list takes no longer than the answer for one file. For a large one, it is worth it only if a
 * program goes on to ask for many files, and does little else than to wait for them. This finds that out from as many
 * questions as take about as long as the list, so the list can never make it take much more than twice as long.
 *
 * A list is used for half a second, or for as long again as it took, but not for what we have changed since.
 */
internal class Siblings(
    private val client: WebDavClient,
    private val kernel: KernelView,
    private val now: () -> Long = System::nanoTime,
) {
    /** Those in a folder that we have asked for at that [time], or null if the server does not say. */
    private inner class Members(
        val change: Long,
        private val time: Long,
        /** Whether they have ETags and the targets of links, unlike in a [Listing]. */
        val isComplete: Boolean = true,
        /** How long it took, or null if that is still to come. */
        duration: Long? = null,
        ask: () -> Map<String, Attributes>?,
    ) {
        @Volatile
        private var lifetime = duration?.let(::lifetimeOf) ?: Long.MAX_VALUE
        val isCurrent get() = now() - time < lifetime

        /** By their names. Whoever needs this first asks for it. */
        val attributes: Map<String, Attributes>? by lazy {
            ask().also { if (duration == null) lifetime = lifetimeOf(now() - time) }
        }
        private val simpleNames by lazy { attributes.orEmpty().keys.mapTo(HashSet(), ::simple) }

        /** Whether the server could find one of these by that [name], which is not in the list. */
        fun mayHave(name: String) = simple(name) in simpleNames

        private fun lifetimeOf(duration: Long) = maxOf(LIFETIME, duration + minOf(duration, MAX_USE))
    }

    private inner class Folder(var count: Int) {
        var members: Members? = null

        /** How many questions there were, one soon after the other, and when the first and the last one came. */
        private var questions = 0
        private var first = 0L
        private var last = 0L

        /** The kernel asks for something in this folder. */
        fun ask() {
            if (questions == 0 || now() - last >= SOON) start()
            questions++
            last = now()
        }

        private fun start() {
            questions = 0
            first = now()
        }

        /**
         * Whether a list would have taken less time than the last questions, or than they would have taken without one.
         * If the program was too slow, this looks at the next questions, because it can become faster.
         */
        fun needsList(): Boolean {
            if (questions <= 1 + (count - 1) / SMALL) return false
            val isFast = count <= SMALL || now() - first <= 2 * questions * question
            if (!isFast) start()
            return isFast
        }

        /** The last question was the reason for a list. */
        fun listed(members: Members) {
            this.members = members
            start()
            questions = 1
        }
    }

    /** The one that was used last is at the end. */
    private val folders = object : LinkedHashMap<String, Folder>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Folder>) = size > MAX_FOLDERS
    }

    /** How long the server took to answer the last question about one file. */
    @Volatile
    private var question = 0L

    private fun ask(folder: String): Map<String, Attributes>? = try {
        HashMap<String, Attributes>().also { client.list(folder, withETags = true, it::put) }
    } catch (_: IOException) {
        null
    }

    /**
     * The attributes of what is at [path], or null if that has to be asked for. Fails if there is nothing. They do not
     * always have an ETag, unless this is called [withETag].
     */
    fun find(path: String, withETag: Boolean = false): Attributes? {
        if (path == "/") return null
        val folder = folderOf(path)
        val name = path.substringAfterLast('/')
        val members = synchronized(this) { membersFor(folder, withETag) } ?: return null
        val attributes = members.attributes ?: return null
        synchronized(this) { if (members.isComplete) count(folder, attributes.size) }
        if (kernel.hasChanged(path, members.change)) return null
        // The server can find a file by several names, and the list has only one of them.
        val found = attributes[name] ?: if (members.mayHave(name)) return null else throw missing(path)
        return found.takeIf { members.isComplete || it.target == null }
    }

    private fun membersFor(path: String, withETag: Boolean): Members? {
        val folder = folders[path] ?: return null
        folder.ask()
        folder.members?.takeIf { it.isCurrent && (it.isComplete || !withETag) }?.let { return it }
        if (!folder.needsList()) return null
        return Members(kernel.change, now()) { ask(path) }.also {
            forgetOld()
            folder.listed(it)
        }
    }

    /** These can be large. */
    private fun forgetOld() {
        for (folder in folders.values) if (folder.members?.isCurrent == false) folder.members = null
    }

    /** Asks for one file with [find], and remembers how long that takes. */
    fun timed(find: () -> Attributes): Attributes {
        val start = now()
        try {
            return find()
        } finally {
            question = now() - start
        }
    }

    private fun simple(name: String) = Normalizer.normalize(name, Normalizer.Form.NFKD).uppercase().lowercase()

    private fun missing(path: String) = StatusException(NOT_FOUND, "PROPFIND $path")

    private fun count(path: String, count: Int): Folder? {
        if (count > MAX_FILES) return null.also { folders.remove(path) }
        return folders.getOrPut(path) { Folder(count) }.also { it.count = count }
    }

    /** The kernel gets this [listing] of the [folder]. */
    @Synchronized
    fun listed(folder: String, listing: Listing) {
        forgetOld()
        val members = Members(listing.change, listing.time, isComplete = false, listing.duration) {
            HashMap<String, Attributes>().also {
                listing.forEachFrom(0) { name, attributes, _ -> true.also { _ -> it[name] = attributes } }
            }
        }
        count(folder, listing.count)?.members = members
    }

    /** We have made this [folder], so there is nothing in it. */
    @Synchronized
    fun created(folder: String) {
        folders[folder] = Folder(0).apply { members = Members(kernel.change, now(), duration = 0) { emptyMap() } }
    }

    /** What is at [path] is not what the list says anymore. */
    @Synchronized
    fun forget(path: String) {
        folders[folderOf(path)]?.members = null
    }

    /** We have made, moved or deleted what is at [path]. That also changes the folder that it is in. */
    @Synchronized
    fun changed(path: String) {
        folders.keys.removeIf { it.isIn(path) }
        val folder = folderOf(path)
        if (folder != "/") forget(folder)
    }

    private companion object {
        const val MAX_FOLDERS = 64

        /** In a folder. A list of so many takes about 5 MB of memory. */
        const val MAX_FILES = 20_000

        /** How many files make a list take as long as one question. */
        const val SMALL = 200
        const val NOT_FOUND = 404

        /** For how long a list can be used after it was asked for. */
        val LIFETIME = Duration.ofMillis(500).toNanos()

        /** The most for one that took long, after it is there. */
        val MAX_USE = Duration.ofSeconds(2).toNanos()

        /** How soon somebody has to ask again. */
        val SOON = Duration.ofSeconds(1).toNanos()
    }
}
