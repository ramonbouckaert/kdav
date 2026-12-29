package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.client.folderOf
import io.bouckaert.kdav.fuse.client.nameOf
import io.bouckaert.kdav.fuse.client.pathIn
import java.time.Duration

/**
 * Asks for the next files when a program opens one after the other, as if it wants to read all of a folder. This is
 * only for small files. Each [Start] is used once, and only within a second, because this is not a cache.
 */
internal class FilesAhead(
    private val client: WebDavClient,
    private val kernel: KernelView,
    private val now: () -> Long = System::nanoTime,
) {
    private inner class Folder(listing: Listing) {
        private val time = now()
        val isCurrent get() = now() - time < REMEMBERED

        /** How long the files are, by their names. */
        val sizes = LinkedHashMap<String, Long>()
        val succession: Succession

        init {
            listing.forEachFrom(0) { name, attributes, _ ->
                if (attributes.isFile) sizes[name] = attributes.size
                true
            }
            succession = Succession(sizes.keys.toList())
        }
    }

    private class Question(val start: Start, val change: Long)

    /** Those that a program has looked into last, by their paths. */
    private val folders = LastUsed<Folder>(MAX_FOLDERS)

    /** What nobody has opened yet, by paths. */
    private val questions = EarlyQuestions<Question>(MAX_QUESTIONS) { it.start.isCurrent }

    /** A program has got this [listing] of the [folder]. */
    @Synchronized
    fun listed(folder: String, listing: Listing) {
        if (listing.count > MAX_FILES) folders.remove(folder) else folders[folder] = Folder(listing)
    }

    /** A program opens the file at [path] to read it. Returns what was asked for before that, and asks for more. */
    @Synchronized
    fun open(path: String): Start? {
        questions.forgetOld()
        val question = questions.take(path)
        val name = folderOf(path)
        val folder = folders[name]?.takeIf { it.isCurrent }
        if (folder != null) {
            for (next in folder.succession.after(nameOf(path)).take(MAX_QUESTIONS)) {
                askFor(pathIn(name, next), folder.sizes.getValue(next))
            }
        }
        return question?.takeUnless { kernel.hasChanged(path, it.change) }?.start
    }

    /** Forgets what is too old to be used. */
    @Synchronized
    fun forgetOld() {
        questions.forgetOld()
        folders.values.removeIf { !it.isCurrent }
    }

    private fun askFor(path: String, size: Long) {
        // If the kernel still has the content, only the version is needed.
        if (size !in 1..Start.SIZE || kernel.cached(path) != null) return
        questions.ask(path) {
            val change = kernel.change
            Question(Start(client, path, size, now), change)
        }
    }

    private companion object {
        const val MAX_FOLDERS = 8

        /** In a folder. */
        const val MAX_FILES = 1000

        /** At the same time. */
        const val MAX_QUESTIONS = 8

        /** After this, a program is not likely to go on. */
        val REMEMBERED = Duration.ofMinutes(1).toNanos()
    }
}
