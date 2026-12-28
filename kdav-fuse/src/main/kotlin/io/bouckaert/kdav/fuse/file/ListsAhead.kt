package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes
import io.bouckaert.kdav.fuse.client.WebDavClient
import java.io.IOException
import java.time.Duration
import java.util.concurrent.ExecutionException

/**
 * Lists folders, and asks for the lists of the next ones when a program goes through one after the other, like `find`
 * or `grep -r`. Such a list is used once, and only within a second, because this is not a cache. What a program does in
 * a folder can take longer than that. So this starts with few, and asks for more only as long as they are used.
 */
internal class ListsAhead(
    private val client: WebDavClient,
    private val kernel: KernelView,
    private val now: () -> Long = System::nanoTime,
) {
    private inner class Folder(names: List<String>) {
        private val time = now()
        val isCurrent get() = now() - time < REMEMBERED
        val succession = Succession(names, startsWithFirst = true)

        /** How many lists to ask for. */
        var count = FIRST
    }

    private inner class Question(path: String) {
        private val time = now()
        val change = kernel.change
        private val answer = client.startListing(path)

        /** An answer that is still to come is as new as that to any other question. */
        val isCurrent get() = !answer.isDone || now() - time < CURRENT

        /** Waits for the answer. Null if there is none, for whatever reason: who asks once more will see that. */
        fun await(): Listing? = try {
            val read = answer.get()
            newListing(change, time).also { read(it::add) }
        } catch (_: ExecutionException) {
            null
        } catch (_: IOException) {
            null
        }
    }

    /** Those that a program has looked into last, by their paths. */
    private val folders = object : LinkedHashMap<String, Folder>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Folder>) = size > MAX_FOLDERS
    }

    /** What nobody has looked into yet, by paths. */
    private val questions = HashMap<String, Question>()

    /** What is in the folder at [path], which a program wants to know. */
    fun list(path: String): Listing {
        val question = synchronized(this) { next(path) }
        val listing = question?.await()?.takeUnless { kernel.hasChangedIn(path, it.change) }
            ?: newListing(kernel.change, now()).also {
                client.list(path, found = it::add)
                it.duration = now() - it.time
            }
        synchronized(this) { remember(path, listing) }
        return listing
    }

    /** Returns the question about [path] if there is one, and asks for what comes after that. */
    private fun next(path: String): Question? {
        val question = questions.remove(path)
        val isUseful = question != null && question.isCurrent
        questions.values.removeIf { !it.isCurrent }
        if (path == "/") return null
        val parent = folderOf(path)
        val folder = folders[parent]?.takeIf { it.isCurrent } ?: return question?.takeIf { isUseful }
        // Nobody knows yet whether these are used if there was no question.
        if (question != null) folder.count = if (isUseful) minOf(2 * folder.count, MAX_QUESTIONS) else FIRST
        for (next in folder.succession.after(path.substringAfterLast('/')).take(folder.count)) {
            val other = pathIn(parent, next)
            if (other !in questions && questions.size < MAX_QUESTIONS) questions[other] = Question(other)
        }
        return question?.takeIf { isUseful }
    }

    private fun remember(path: String, listing: Listing) {
        folders.remove(path)
        if (listing.count > MAX_FILES) return
        val names = mutableListOf<String>()
        listing.forEachFrom(0) { name, attributes, _ ->
            if (attributes.isFolder && name != "." && name != "..") names += name
            true
        }
        if (names.size > 1) folders[path] = Folder(names)
    }

    private fun newListing(change: Long, time: Long) = Listing(change, time).apply {
        add(".", Attributes(isFolder = true))
        add("..", Attributes(isFolder = true))
    }

    private companion object {
        /** These can be in one another, and a program goes on with the outer ones after the inner ones. */
        const val MAX_FOLDERS = 64

        /** In a folder. */
        const val MAX_FILES = 1000
        const val FIRST = 2

        /** At the same time. */
        const val MAX_QUESTIONS = 8

        /** For how long an answer can be used. */
        val CURRENT = Duration.ofSeconds(1).toNanos()

        /** After this, a program is not likely to go on. */
        val REMEMBERED = Duration.ofMinutes(10).toNanos()
    }
}
