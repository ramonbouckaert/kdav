package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes
import io.bouckaert.kdav.fuse.client.ListsReceiver
import io.bouckaert.kdav.fuse.client.MoreLists
import io.bouckaert.kdav.fuse.client.Quota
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
 *
 * If the server can do that, everything that is needed at the same time is in one request ([Answer]). The first list is
 * the one that somebody waits for, and the others come after it.
 */
internal class Folders(
    private val client: WebDavClient,
    private val kernel: KernelView,
    private val now: () -> Long = System::nanoTime,
) {
    private inner class Folder {
        /** The last list of what is in it. */
        var listing: Listing? = null

        /** What brings the lists of all that is in it, although the last one can still be used until then. */
        var deepAnswer: Answer? = null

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
                null -> {
                    duration = last.duration
                    learnAnswer(last.delay)
                }
                // Nobody has wanted the rest. How long that takes matters only if programs have waited for longer.
                is CancellationException -> duration = 2 * last.duration
                is StatusException -> duration = Long.MAX_VALUE
            }
        }
    }

    /** Where there can be an answer to a question about a path. */
    private interface Place {
        /** Whether there is no need to ask the server again. */
        val isNew: Boolean

        fun find(): Found?

        /** Like [find], but also waits for what is still on its way, as long as that is worth it. */
        fun await(): Found?
    }

    /** In a [listing], which is about what has this [name] in a [folder], or that itself if this is empty. */
    private inner class PlaceInList(
        private val folder: Folder,
        private val listing: Listing,
        private val name: String,
    ) : Place {
        override val isNew get() = listing.isNew

        override fun find(): Found? = listing.find(name)

        override fun await(): Found? {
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

    /** The folder at [path] is on the [way] to another one. */
    private class PlaceOnWay(private val way: Way, private val path: String) : Place {
        override val isNew get() = way.isNew

        override fun find(): Found? = way.find(path)

        override fun await(): Found? {
            way.await(path)
            return find()
        }
    }

    /** What a program probably needs after a folder that it uses. */
    private class Guess(
        /** The next folders, in this order. */
        val folders: List<String> = emptyList(),
        /** Whether it also needs all that is in them, and in the folder that it uses. */
        val isDeep: Boolean = false,
        /** Whether it has just come to this folder. Otherwise, all this has been asked for already. */
        val isNew: Boolean = false,
    )

    /** The server has not sent this list yet. If it does not, the folder keeps the [last] one. */
    private class Pending(val folder: Folder, val listing: Listing, val last: Listing?)

    /**
     * Receives the answer to one request, which has the list of the folder that is asked for [first], and then those of
     * [others]. On the [way] to it are the folders in which it is. The server leaves out what is too much, and then
     * whoever waits for that gets it with a request of its own.
     */
    private inner class Answer(
        private val first: Pending,
        others: List<Pending> = emptyList(),
        private val more: MoreLists? = null,
        private val way: Way? = null,
    ) : ListsReceiver {
        private val others = others.associateByTo(HashMap()) { it.listing.path }

        /** Whether something can still come. */
        @Volatile
        var isArriving = true
            private set
        private var isWayDone = way == null
        private var isFirstDone = false

        fun receive() {
            val path = first.listing.path
            val failure = try {
                if (client.hasLists) client.lists(path, more, this) else client.list(path, first.listing::add)
                null
            } catch (e: Throwable) { // whatever it is, because programs would wait forever
                e
            }
            endWay()
            endFirst(failure)
            giveUpOthers()
            isArriving = false
        }

        override fun ancestor(path: String, attributes: Attributes, quota: Quota?) {
            way?.add(path, attributes, quota)
        }

        override fun found(name: String, attributes: Attributes) {
            endWay()
            // It can take long until somebody wants the rest of this one, and until then, nothing else comes.
            if (first.listing.count >= Listing.MANY) giveUpOthers()
            else if (more?.isDeep == true) expectListOf(first.listing.path, name, attributes)
            first.listing.add(name, attributes)
        }

        override fun end() = endFirst(null)

        override fun list(path: String, content: List<Pair<String, Attributes>>) {
            val pending = others.remove(path)
            // If there is one already, that was to be used until this one is here.
            val listing = pending?.listing ?: newListing(path)
            if (more?.isDeep == true) for ((name, attributes) in content) expectListOf(path, name, attributes)
            listing.fill { found -> content.forEach { (name, attributes) -> found(name, attributes) } }
            synchronized(this@Folders) {
                if (pending != null) {
                    arriving -= listing
                } else {
                    val folder = folderAt(path)
                    if (folder.listing.let { it == null || it.time - listing.time <= 0 }) folder.listing = listing
                }
            }
        }

        /**
         * A program can know what has this [name] as soon as the [folder] has it. If that is a folder too, its list
         * comes soon, so nobody should ask for that again.
         */
        private fun expectListOf(folder: String, name: String, attributes: Attributes) {
            if (name.isEmpty() || !attributes.isFolder) return
            val path = pathIn(folder, name)
            synchronized(this@Folders) {
                if (path !in others && !isNew(path)) others[path] = pending(newListing(path))
            }
        }

        /** For a list that we have not asked for by its name, but by that of a folder around it. */
        private fun newListing(path: String) =
            first.listing.run { Listing(path, change, isDeep = true, time, this@Folders.now) }

        private fun endWay() {
            if (!isWayDone) way?.end()
            isWayDone = true
        }

        private fun endFirst(failure: Throwable?) {
            if (isFirstDone) return
            isFirstDone = true
            first.listing.end(failure)
            synchronized(this@Folders) {
                arriving -= first.listing
                first.folder.learn(first.listing)
            }
        }

        private fun giveUpOthers() {
            for (pending in others.values) {
                if (!pending.listing.giveUp()) {
                    start(Answer(pending))
                    continue
                }
                synchronized(this@Folders) {
                    arriving -= pending.listing
                    if (pending.folder.listing === pending.listing) pending.folder.listing = pending.last
                }
            }
            others.clear()
        }
    }

    private fun start(answer: Answer) {
        thread(isDaemon = true, name = "list") { answer.receive() }
    }

    private val folders = LastUsed<Folder>(MAX_FOLDERS)

    /** Those that are on their way. */
    private val arriving = HashSet<Listing>()

    /** What the server has last said about the folders on the way to another one. */
    private var way: Way? = null

    /** How long the server needs for one answer, if nothing goes wrong. */
    private var answer = Duration.ofMillis(100).toNanos()

    /** When it was last known how long that takes. */
    private var answered = now()

    /**
     * The server has needed that [duration]. Many answers take longer than they have to, so this rises slowly, but the
     * network can also be another one by now. If there are few answers, each of them has to count more.
     */
    private fun learnAnswer(duration: Long) {
        val steps = ((now() - answered) / STEP).coerceIn(1, MAX_STEPS)
        answered = now()
        answer = minOf(duration, answer + steps * (answer / 8 + Duration.ofMillis(1).toNanos()))
    }

    /** What is in the folder at [path], for a program that reads it and then closes this. This does not wait for it. */
    fun list(path: String): Listing {
        val guess = guess(path)
        synchronized(this) {
            val folder = folderAt(path)
            folder.used = now()
            folder.folders.start()
            val last = lastOf(path)?.takeIf { it.open() }
                ?: return ask(listOf(path) + guess.folders, guess.isDeep, isRead = true)
            askAhead(guess)
            return last
        }
    }

    /** A program uses the folder at [path]. If it goes from one to the next, these are those that it needs soon. */
    private fun guess(path: String): Guess {
        if (path == "/") return Guess() // there are no others next to it
        val next = next(path, if (client.hasLists) MAX_AHEAD else Walk.MAX, Folder::folders, Listing::folders).keys
        if (!client.hasLists) return Guess(next.toList(), isNew = true)
        return synchronized(this) {
            val isDeep = goesDeep(path)
            // After the last one in a folder, it goes on with those that are next to that.
            val way = generateSequence(path) { last -> folderOf(last).takeIf { isDeep && it != "/" } }
            val after = way.map(::after).takeWhile { it != null }.flatMap { it.orEmpty() }
            Guess((next + after).distinct().take(MAX_AHEAD), isDeep, isNew = next.isNotEmpty())
        }
    }

    /** The folders to which a program goes soon after that at [path]. Null if it is not on its way there. */
    private fun after(path: String): List<String>? {
        val parent = folderOf(path)
        return folders[parent]?.folders?.after(nameOf(path))?.map { pathIn(parent, it) }
    }

    /** Whether a program that is at [path] goes through all that is in one folder before it goes to the next. */
    private fun goesDeep(path: String): Boolean {
        val parent = folderOf(path)
        val isIn = parent != "/" && folders[folderOf(parent)]?.folders?.goDeep(nameOf(parent)) == true
        return folders[parent]?.folders?.run { if (isIn) goDeep(nameOf(path)) else isDeep } == true
    }

    /**
     * The files that a program may open soon if it opens the one at [path] now, by their paths. This has the attributes
     * of the last list, however old that is.
     */
    fun filesAfter(path: String): Map<String, Attributes> =
        next(path, Walk.MAX, Folder::files, Listing::files)

    private fun next(
        path: String,
        max: Int,
        walk: Folder.() -> Walk,
        order: Listing.() -> Succession,
    ): Map<String, Attributes> {
        val parent = folderOf(path)
        val (folder, listing) = synchronized(this) { folders[parent]?.let { it to it.listing } } ?: return emptyMap()
        // Finding out the order can take a while for a large folder, so nobody else waits for that.
        val names = folder.walk().next(nameOf(path), listing?.takeIf { it.isComplete }?.order(), max)
        return names.mapNotNull { name -> listing?.lastOf(name)?.let { pathIn(parent, name) to it } }.toMap()
    }

    /** What there is at [path]. Fails if the server does not say that. */
    fun find(path: String): Found {
        // The kernel asks for the first folder on the way to any other, so that does not mean anything.
        val guess = if (path == "/") Guess() else {
            synchronized(this) { folderAt(folderOf(path)).use() }
            guess(folderOf(path))
        }
        val known = placesOf(path).firstNotNullOfOrNull { it.find() }
        // Another list would not say more than a new one, even if that is still on its way.
        if (known == null && placesOf(path).none { it.isNew }) askFor(path, guess) else askAhead(guess)
        return known ?: placesOf(path).firstNotNullOfOrNull { it.await() } ?: findAlone(path)
    }

    /**
     * Where to look for [path]: on the way to another folder, in the list of the folder there, if it is one, and in
     * that of the one around it.
     */
    @Synchronized
    private fun placesOf(path: String): List<Place> {
        fun placeIn(at: String, name: String): Place? {
            val folder = folders[at]
            val listing = folder?.listing?.takeUnless { kernel.hasNews(path, it.change, it.time) }
            return listing?.let { PlaceInList(folder, it, name) }
        }
        return listOfNotNull(
            way?.takeIf { it.has(path) && !kernel.hasNews(path, it.change, it.time) }?.let { PlaceOnWay(it, path) },
            placeIn(path, ""),
            if (path == "/") null else placeIn(folderOf(path), nameOf(path)),
        )
    }

    /**
     * Asks for lists that say what is at [path], and what the kernel wants to know after that. It has forgotten all
     * folders after a second, and then asks for one after the other, on the way to the one that it needs. It does not
     * say which one that is, so this guesses that it is the last one again. The program may go on as in this [guess].
     */
    @Synchronized
    private fun askFor(path: String, guess: Guess) {
        val folder = folderOf(path)
        // The last one is needed first, because the server also says what is on the way to it.
        val way = wayFrom(path).filter { folderAt(it).isQuick }
        val wanted = if (path in way || !folderAt(folder).isQuick) way else way + folder
        val missing = wanted.filter { !isNew(it) }
        when {
            missing.isEmpty() -> askAhead(guess)
            // Nobody needs everything that is in the folders on the way.
            guess.isDeep && folder in missing -> ask(listOf(folder) + guess.folders, isDeep = true)
            guess.isDeep -> ask(missing)
            else -> ask(missing + guess.folders)
        }
    }

    /** Asks for the first folder, if there is a need for that. Returns the way that says how much room there is. */
    @Synchronized
    fun askWay(): Way? {
        if (placesOf("/").none { it.isNew || it.find() != null }) askFor("/", Guess())
        return way?.takeIf { it.quota.isCurrent }
    }

    /** The folders from the last one that was used in [path] up to that, or nothing if there is none. */
    private fun wayFrom(path: String): List<String> {
        val last = folders.filterKeys { it.isIn(path) }.minByOrNull { it.value.age } ?: return emptyList()
        if (last.value.age >= REMEMBERED) return emptyList()
        return generateSequence(last.key) { folder -> folderOf(folder).takeIf { folder != path } }.toList()
    }

    private fun folderAt(path: String) = folders.getOrPut(path, ::Folder)

    /** The last list of the folder at [path], unless we have changed something there since. */
    private fun lastOf(path: String): Listing? =
        folders[path]?.listing?.takeUnless { kernel.hasChangedIn(path, it.change) }

    /** Whether there is no need to ask for the list of the folder at [path], or [isDeep] for all lists in there. */
    private fun isNew(path: String, isDeep: Boolean = false): Boolean = lastOf(path)?.let {
        it.isNew && (!isDeep || it.isDeep || folders[path]?.deepAnswer?.isArriving == true)
    } == true

    /** Whether there were so many files in the folder at [path] that its list does not fit in with others. */
    private fun isLarge(path: String): Boolean = folders[path]?.listing.let { it != null && it.count >= Listing.MANY }

    /** Asks for what a program needs after a folder that it uses, but only when many of these are missing. */
    @Synchronized
    private fun askAhead(guess: Guess) {
        val missing = guess.folders.filter { !isNew(it, guess.isDeep) }
        if (!guess.isNew || missing.isEmpty()) return
        // With each step, there is one more. One request for several of them is better, and there is still time.
        val isEarly = guess.folders.indexOf(missing.first()) >= maxOf(guess.folders.size / 2, 1)
        if (!client.hasLists || !isEarly) ask(missing, guess.isDeep)
    }

    /**
     * Asks for the list of the first of these [paths], and for those of the others that are not new. If this [isDeep],
     * it also asks for all that is in them. Returns the first one, which is already open if it [isRead].
     */
    @Synchronized
    private fun ask(paths: List<String>, isDeep: Boolean = false, isRead: Boolean = false): Listing {
        forgetOld()
        val path = paths.first()
        val first = pending(path, isDeep)
        if (isRead) first.listing.open()
        val others = paths.distinct().filter { it != path && !isNew(it, isDeep) }
        if (!client.hasLists) {
            start(Answer(first))
            for (other in others) start(Answer(pending(other)))
        } else if (isLarge(path) && others.isNotEmpty()) {
            start(Answer(first, way = newWay(path)))
            ask(others, isDeep)
        } else {
            val small = others.filter { !isLarge(it) }
            val more = if (small.isEmpty() && !isDeep) null else MoreLists(small, isDeep, MAX_MORE)
            // A list that is new can still be used. Then this is only about what is in there.
            val (known, unknown) = small.partition { isNew(it) }
            val answer = Answer(first, unknown.map { pending(it, isDeep) }, more, newWay(path))
            for (folder in known) folderAt(folder).deepAnswer = answer
            start(answer)
        }
        return first.listing
    }

    /** Has questions about the folder at [path] wait for a new list, for which the server is asked now. */
    private fun pending(path: String, isDeep: Boolean = false): Pending =
        pending(Listing(path, kernel.change, isDeep, now = now))

    private fun pending(listing: Listing): Pending {
        val folder = folderAt(listing.path)
        val pending = Pending(folder, listing, last = folder.listing)
        folder.listing = listing
        arriving += listing
        return pending
    }

    /** The folders on the way to that at [path], for which the server is asked now. Null if there is no need. */
    private fun newWay(path: String): Way? {
        if (path == "/" || way.let { it != null && it.isNew && it.has(folderOf(path)) }) return null
        return Way(path, kernel.change, now).also { way = it }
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
            listing = Listing(path, kernel.change, isDeep = true, now = now).apply { fill { } }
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
        if (way?.isCurrent == false) way = null
        var room = MAX_FILES
        for (folder in folders.sequencedValues().reversed()) {
            val listing = folder.listing?.takeUnless { it.isNew || it.isCurrent } ?: continue
            if (listing.count <= room && now() - listing.time < REMEMBERED) room -= listing.count
            else folder.listing = null
        }
    }

    private companion object {
        const val MAX_FOLDERS = 2048

        /** How many folders can be asked for at once, before a program needs them. */
        const val MAX_AHEAD = 64

        /** How many files can come with a list for which somebody waits. They take about as long as that. */
        const val MAX_MORE = Listing.MANY - 2

        /** In all lists that are too old. */
        const val MAX_FILES = 20_000

        /** After this, a program is not likely to go on where it was. */
        val REMEMBERED = Duration.ofMinutes(10).toNanos()

        /** In nanoseconds. */
        const val SECOND = 1e9

        /** After so much time, and each more, an answer counts like one more, but only like [MAX_STEPS]. */
        val STEP = Duration.ofMillis(100).toNanos()
        const val MAX_STEPS = 16L

        /** After this, it counts only half how long a list took. In nanoseconds: a minute. */
        const val HALF_LIFE = 60e9

        /** This is so short that nobody notices it. */
        val LITTLE = Duration.ofMillis(10).toNanos()
    }
}
