package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes
import io.bouckaert.kdav.fuse.client.Status
import io.bouckaert.kdav.fuse.client.StatusException
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.client.folderOf
import io.bouckaert.kdav.fuse.client.isIn
import io.bouckaert.kdav.fuse.client.nameOf
import java.io.IOException
import java.text.Normalizer
import java.time.Duration
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future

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
        val time: Long,
        /** Whether they have ETags and the targets of links, unlike in a [Listing]. */
        val isComplete: Boolean = true,
        ask: () -> Map<String, Attributes>?,
    ) {
        /** Whether the kernel got this as the list of the folder. */
        var isListed = false

        /** What is still to come is as new as the answer to any other question. */
        @Volatile
        private var lifetime = Long.MAX_VALUE
        val isCurrent get() = now() - time < lifetime

        /** By their names. Whoever needs this first asks for it. */
        val attributes: Map<String, Attributes>? by lazy {
            ask().also { arrived() }
        }
        private val simpleNames by lazy { attributes.orEmpty().keys.mapTo(HashSet(), ::simple) }

        /** Whether the server could find one of these by that [name], which is not in the list. */
        fun mayHave(name: String) = simple(name) in simpleNames

        /** The list is there, which took that [duration]. */
        fun arrived(duration: Long = now() - time) {
            if (lifetime == Long.MAX_VALUE) lifetime = maxOf(LIFETIME, duration + minOf(duration, MAX_USE))
        }
    }

    private inner class Folder(var count: Int) {
        var members: Members? = null

        /** When there was no answer to [askAhead], maybe because there is too much in this folder. */
        @Volatile
        var failed: Long? = null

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

    private val folders = LastUsed<Folder>(MAX_FOLDERS)

    /** How long the server took to answer the last question about one file. */
    @Volatile
    private var question = 0L

    /**
     * Asks for a list of the [folder], and does not wait for it. That is only worth it if there is not much in it.
     * Returns false if there will be no list. For the first folder, this finds out whether it is worth it.
     */
    @Synchronized
    fun askAhead(folder: String): Boolean {
        val entry = folders[folder] ?: if (folder == "/") count(folder, 0) else return false
        val hasFailed = entry.failed?.let { now() - it < REMEMBERED } ?: false
        if (entry.count > SMALL || hasFailed) return false
        if (entry.members?.let { it.isCurrent && it.isComplete } == true) return true
        forgetOld()
        val change = kernel.change
        val time = now()
        val answer = client.startListing(folder, withETags = true)
        val members = Members(change, time) { read(answer) ?: null.also { entry.failed = now() } }
        answer.whenComplete { _, _ -> members.arrived() }
        entry.members = members
        return true
    }

    private fun read(answer: Future<((String, Attributes) -> Unit) -> Unit>): Map<String, Attributes>? = try {
        LinkedHashMap<String, Attributes>().also { answer.get()(it::put) }
    } catch (_: ExecutionException) {
        null
    } catch (_: IOException) {
        null
    }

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
        val name = nameOf(path)
        val members = synchronized(this) { membersFor(folder, withETag) } ?: return null
        val attributes = members.attributes ?: return null
        synchronized(this) { if (members.isComplete) counted(folder, attributes.size) }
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

    /** Forgets lists that are not used anymore, because they can be large. */
    @Synchronized
    fun forgetOld() {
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

    private fun missing(path: String) = StatusException(Status.NOT_FOUND, "PROPFIND $path")

    private fun counted(path: String, count: Int): Folder? {
        if (count <= MAX_FILES) return count(path, count)
        folders.remove(path)
        return null
    }

    private fun count(path: String, count: Int) = folders.getOrPut(path) { Folder(count) }.also { it.count = count }

    /**
     * What is in the [folder], if we have just asked for that, like when somebody goes back to the folder that the last
     * one is in. The kernel gets each list only once, so that who asks again gets a new one.
     */
    fun listing(folder: String): Listing? {
        val members = synchronized(this) {
            val last = folders[folder]?.members ?: return null
            if (!last.isCurrent || !last.isComplete || last.isListed) return null
            last.also { it.isListed = true }
        }
        val attributes = members.attributes ?: return null
        if (kernel.hasChangedIn(folder, members.change)) return null
        return Listing(members.change, members.time).apply {
            addDots()
            attributes.forEach(::add)
        }
    }

    /** The kernel gets this [listing] of the [folder]. */
    @Synchronized
    fun listed(folder: String, listing: Listing) {
        // If it is from here, the one that is here has more.
        if (folders[folder]?.members?.let { it.isListed && it.time == listing.time } == true) return
        forgetOld()
        val members = Members(listing.change, listing.time, isComplete = false) {
            HashMap<String, Attributes>().also {
                listing.forEachFrom(0) { name, attributes, _ -> true.also { _ -> it[name] = attributes } }
            }
        }
        members.arrived(listing.duration)
        counted(folder, listing.count)?.members = members
    }

    /** We have made this [folder], so there is nothing in it. */
    @Synchronized
    fun created(folder: String) {
        val nothing = Members(kernel.change, now()) { emptyMap() }.apply { arrived(duration = 0) }
        folders[folder] = Folder(0).apply { members = nothing }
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
        const val MAX_FOLDERS = 256

        /** In a folder. A list of so many takes about 5 MB of memory. */
        const val MAX_FILES = 20_000

        /** How many files make a list take as long as one question. */
        const val SMALL = 200

        /** For how long a list can be used after it was asked for. */
        val LIFETIME = Duration.ofMillis(500).toNanos()

        /** The most for one that took long, after it is there. */
        val MAX_USE = Duration.ofSeconds(2).toNanos()

        /** After this, a folder can have less in it. */
        val REMEMBERED = Duration.ofMinutes(10).toNanos()

        /** How soon somebody has to ask again. */
        val SOON = Duration.ofSeconds(1).toNanos()
    }
}
