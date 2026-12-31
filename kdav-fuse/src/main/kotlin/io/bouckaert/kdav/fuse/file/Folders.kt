package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes
import io.bouckaert.kdav.fuse.client.Status
import io.bouckaert.kdav.fuse.client.StatusException
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.client.folderOf
import io.bouckaert.kdav.fuse.client.isIn
import io.bouckaert.kdav.fuse.client.nameOf
import io.bouckaert.kdav.fuse.client.pathIn
import java.time.Duration
import java.util.concurrent.CancellationException
import kotlin.concurrent.thread
import kotlin.math.pow

/**
 * Knows what the server has said about folders, and asks for it.
 *
 * The kernel asks about one path after the other, and has to wait for a round trip each time. The list of a folder has
 * the answers for all that is in it. So this rather asks for lists, if that does not take much longer, and also for
 * those that a program probably needs next. Each [Listing] decides how long it can be used.
 */
internal class Folders(
    private val client: WebDavClient,
    private val kernel: KernelView,
    private val now: () -> Long = System::nanoTime,
) {
    private inner class Folder {
        /** The last list of what is in it. */
        var listing: Listing? = null

        /** How long the last list took. Null if nobody knows. */
        private var duration: Long? = null

        /** When that was. */
        private var learned = 0L

        /**
         * How long the next list may take. The last one can have been slow for any reason, and only another one shows
         * that this has passed, so it counts less and less.
         */
        private val expected get() = (duration ?: 0) * 0.5.pow((now() - learned) / HALF_LIFE)

        /** When a program last wanted to know anything about what is in it. Null if none has. */
        var used: Long? = null
        val age: Long get() = used?.let { now() - it } ?: Long.MAX_VALUE

        /**
         * How much time lists have lately saved programs, or would have if there had been any: as long as single
         * answers to all questions take, but without the time for which programs have waited for lists.
         */
        private var saved = 0L

        /** How programs go through the files in it. They often use only one, and the others can be large. */
        val files = Walk(first = 0, now)

        /** How programs go through the folders in it. */
        val folders = Walk(first = 2, now)

        /** A program wants to know something about one of the files. */
        fun use() {
            // The more time has passed since the last answer, the less likely it is that many questions follow. What
            // the next list takes is always enough, or there would be one because of what was long ago.
            val idle = maxOf(age - answer, 0)
            saved = (minOf(saved, duration ?: saved) * 0.5.pow(idle / SECOND)).toLong() + answer
            used = now()
        }

        /** A program has waited for so long because of a list. */
        fun pay(time: Long) {
            saved -= time
            used = now()
        }

        /**
         * For how long a question may wait for a list. Nobody knows how many more there will be. With this, programs
         * never wait for much longer than they would have to without lists, even if these are of no use to them.
         */
        val patience: Long get() = 2 * maxOf(saved, answer) + LITTLE

        /** Whether it is worth it to ask for a list, as far as anybody knows. */
        val isQuick: Boolean get() = expected <= patience

        /** The [last] list has ended. */
        fun learn(last: Listing) {
            learned = now()
            when (last.failure) {
                null -> duration = last.duration.also(::learnAnswer)
                // Nobody has wanted the rest. How long that takes matters only if programs have waited for longer.
                is CancellationException -> duration = 2 * last.duration
                is StatusException -> duration = Long.MAX_VALUE
            }
        }
    }

    /** Where a [listing] says something: about what has this [name] in a [folder], or that itself if this is empty. */
    private inner class Place(private val folder: Folder, val listing: Listing, private val name: String) {
        fun find(): Found? = listing.find(name)

        /** Like [find], but also waits for what is still on its way, as long as that is worth it. */
        fun await(): Found? {
            // The folder itself mostly comes first, so it does not matter how much is in there.
            if (name.isEmpty()) listing.await(name, patience = 0)
            else {
                val patience = synchronized(this@Folders) { folder.patience }
                val start = now()
                listing.await(name, patience)
                synchronized(this@Folders) { folder.pay(now() - start) }
            }
            return find()
        }
    }

    private val folders = LastUsed<Folder>(MAX_FOLDERS)

    /** Those that are on their way. */
    private val arriving = HashSet<Listing>()

    /** How long the server needs for one answer, if nothing goes wrong. */
    private var answer = Duration.ofMillis(100).toNanos()

    /** The server has needed that [duration]. Many answers take longer than they have to, so this rises slowly. */
    private fun learnAnswer(duration: Long) {
        answer = minOf(duration, answer + answer / 8 + Duration.ofMillis(1).toNanos())
    }

    /** What is in the folder at [path], for a program that reads it and then closes this. This does not wait for it. */
    fun list(path: String): Listing {
        val listing = synchronized(this) {
            folderAt(path).used = now()
            ask(path, isRead = true)
        }
        askAfter(path)
        return listing
    }

    /** A program uses the folder at [path]. If it goes from one to the next, this asks for those that it needs soon. */
    private fun askAfter(path: String) {
        if (path == "/") return // there are no others next to it
        for (next in next(path, Folder::folders, Listing::folders).keys) ask(next)
    }

    /**
     * The files that a program may open soon if it opens the one at [path] now, by their paths. This has the attributes
     * of the last list, however old that is.
     */
    fun filesAfter(path: String): Map<String, Attributes> = next(path, Folder::files, Listing::files)

    private fun next(path: String, walk: Folder.() -> Walk, order: Listing.() -> Succession): Map<String, Attributes> {
        val parent = folderOf(path)
        val (folder, listing) = synchronized(this) { folders[parent]?.let { it to it.listing } } ?: return emptyMap()
        // Finding out the order can take a while for a large folder, so nobody else waits for that.
        val names = folder.walk().next(nameOf(path), listing?.takeIf { it.isComplete }?.order())
        return names.mapNotNull { name -> listing?.lastOf(name)?.let { pathIn(parent, name) to it } }.toMap()
    }

    /** What there is at [path]. Fails if the server does not say that. */
    fun find(path: String): Found {
        // The kernel asks for the first folder on the way to any other, so that does not mean anything.
        if (path != "/") {
            synchronized(this) { folderAt(folderOf(path)).use() }
            askAfter(folderOf(path))
        }
        return placesOf(path).firstNotNullOfOrNull { it.find() } ?: run {
            // Another list would not say more than a new one, even if that is still on its way.
            if (placesOf(path).none { it.listing.isNew }) askFor(path)
            placesOf(path).firstNotNullOfOrNull { it.await() }
        } ?: findAlone(path)
    }

    /** Where to look for [path]: in the list of the folder there, if it is one, and in that of the one around it. */
    @Synchronized
    private fun placesOf(path: String): List<Place> {
        fun place(at: String, name: String): Place? {
            val folder = folders[at]
            val listing = folder?.listing?.takeUnless { kernel.hasNews(path, it.change, it.time) }
            return listing?.let { Place(folder, it, name) }
        }
        return listOfNotNull(place(path, ""), if (path == "/") null else place(folderOf(path), nameOf(path)))
    }

    /**
     * Asks for lists that say what is at [path], and what the kernel wants to know after that. It has forgotten all
     * folders after a second, and then asks for one after the other, on the way to the one that it needs. It does not
     * say which one that is, so this guesses that it is the last one again.
     */
    @Synchronized
    private fun askFor(path: String) {
        val way = wayFrom(path).filter { folderAt(it).isQuick }
        way.forEach(::ask)
        val folder = folderOf(path)
        if (path !in way && folderAt(folder).isQuick) ask(folder)
    }

    /** The folders from [path] to the last one in there that was used, or nothing if there is none. */
    private fun wayFrom(path: String): List<String> {
        val last = folders.filterKeys { it.isIn(path) }.minByOrNull { it.value.age } ?: return emptyList()
        if (last.value.age >= REMEMBERED) return emptyList()
        return generateSequence(last.key) { folder -> folderOf(folder).takeIf { folder != path } }.toList()
    }

    private fun folderAt(path: String) = folders.getOrPut(path, ::Folder)

    /** The list of the folder at [path], which is already open if it [isRead]. This asks for it if the last is old. */
    @Synchronized
    private fun ask(path: String, isRead: Boolean = false): Listing {
        val folder = folderAt(path)
        val last = folder.listing?.takeUnless { kernel.hasChangedIn(path, it.change) }
        if (last != null && if (isRead) last.open() else last.isNew) return last
        forgetOld()
        val listing = Listing(path, kernel.change, now)
        if (isRead) listing.open()
        folder.listing = listing
        arriving += listing
        thread(isDaemon = true, name = "list") {
            listing.fill { found -> client.list(path, found) }
            synchronized(this) {
                arriving -= listing
                folder.learn(listing)
            }
        }
        return listing
    }

    /** Like [find], but the server says it now. */
    fun findAlone(path: String): Found {
        val start = now()
        val attributes = try {
            client.find(path)
        } catch (e: StatusException) {
            if (e.status == Status.NOT_FOUND) null else throw e
        }
        synchronized(this) { learnAnswer(now() - start) }
        return Found(attributes, now())
    }

    /** We have made the folder at [path], so there is nothing in it. */
    @Synchronized
    fun created(path: String) {
        folders[path] = Folder().apply {
            listing = Listing(path, kernel.change, now).apply { fill { } }
            used = now()
        }
    }

    /** What was at [path] is not there anymore. */
    @Synchronized
    fun gone(path: String) {
        folders.keys.removeIf { it.isIn(path) }
    }

    /** Waits for what programs read in the [folder]. The server cannot go on with these lists if that is moved. */
    fun await(folder: String) =
        synchronized(this) { arriving.filter { it.path.isIn(folder) } }.forEach { it.awaitEnd() }

    /**
     * Forgets lists that are too old. For a while, some of them are still needed to know what comes next, but not if
     * they are large.
     */
    @Synchronized
    fun forgetOld() {
        var room = MAX_FILES
        for (folder in folders.sequencedValues().reversed()) {
            val listing = folder.listing?.takeUnless { it.isNew || it.isCurrent } ?: continue
            if (listing.count <= room && now() - listing.time < REMEMBERED) room -= listing.count
            else folder.listing = null
        }
    }

    private companion object {
        const val MAX_FOLDERS = 256

        /** In all lists that are too old. */
        const val MAX_FILES = 20_000

        /** After this, a program is not likely to go on where it was. */
        val REMEMBERED = Duration.ofMinutes(10).toNanos()

        /** In nanoseconds. */
        const val SECOND = 1e9

        /** After this, it counts only half how long a list took. In nanoseconds: a minute. */
        const val HALF_LIFE = 60e9

        /** This is so short that nobody notices it. */
        val LITTLE = Duration.ofMillis(10).toNanos()
    }
}
