package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.client.folderOf
import io.bouckaert.kdav.fuse.client.nameOf
import io.bouckaert.kdav.fuse.client.pathIn
import java.io.IOException
import java.time.Duration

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
        val succession = Succession(names, startsWithFirst = true, goesBack = true)

        /** How many lists to ask for. */
        var count = FIRST
    }

    private inner class Question(path: String) {
        val change = kernel.change
        private val answer = EarlyAnswer(now) { client.startListing(path) }
        val isCurrent get() = answer.isCurrent

        /** Like [EarlyAnswer.awaitOrNull]. */
        fun await(): Listing? {
            val read = answer.awaitOrNull() ?: return null
            return try {
                Listing(change, answer.time).also {
                    it.addDots()
                    read(it::add)
                }
            } catch (_: IOException) {
                null
            }
        }
    }

    /** Those that a program has looked into last, by their paths. */
    private val folders = LastUsed<Folder>(MAX_FOLDERS)

    /** What nobody has looked into yet, by paths. */
    private val questions = EarlyQuestions(MAX_QUESTIONS, Question::isCurrent)

    /** What is in the folder at [path], which a program wants to know. Something else may [know] it already. */
    fun list(path: String, know: () -> Listing? = { null }): Listing {
        val question = synchronized(this) { next(path) }
        val listing = question?.await()?.takeUnless { kernel.hasChangedIn(path, it.change) } ?: know()
            ?: Listing(kernel.change, now()).also {
                it.addDots()
                client.list(path, found = it::add)
                it.duration = now() - it.time
            }
        synchronized(this) { remember(path, listing) }
        return listing
    }

    /** Returns the question about [path] if there is one, and asks for what comes after that. */
    private fun next(path: String): Question? {
        val question = questions.take(path)
        val isUseful = question != null && question.isCurrent
        questions.forgetOld()
        if (path == "/") return null
        val parent = folderOf(path)
        val folder = folders[parent]?.takeIf { it.isCurrent } ?: return question?.takeIf { isUseful }
        // Nobody knows yet whether these are used if there was no question.
        if (question != null) folder.count = if (isUseful) minOf(2 * folder.count, MAX_QUESTIONS) else FIRST
        for (next in folder.succession.after(nameOf(path)).take(folder.count)) {
            val other = pathIn(parent, next)
            questions.ask(other) { Question(other) }
        }
        return question?.takeIf { isUseful }
    }

    /** Forgets what is too old to be used. */
    @Synchronized
    fun forgetOld() {
        questions.forgetOld()
        folders.values.removeIf { !it.isCurrent }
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

    private companion object {
        /** These can be in one another, and a program goes on with the outer ones after the inner ones. */
        const val MAX_FOLDERS = 64

        /** In a folder. */
        const val MAX_FILES = 1000
        const val FIRST = 2

        /** At the same time. */
        const val MAX_QUESTIONS = 8

        /** After this, a program is not likely to go on. */
        val REMEMBERED = Duration.ofMinutes(10).toNanos()
    }
}
