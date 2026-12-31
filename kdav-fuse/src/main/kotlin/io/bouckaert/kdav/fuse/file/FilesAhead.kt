package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes
import io.bouckaert.kdav.fuse.client.WebDavClient

/**
 * Asks for the next files when a program opens one after the other, as if it wants to read all of a folder. This is
 * only for small files. Each [Start] is used once, and only within a second, because this is not a cache.
 */
internal class FilesAhead(
    private val client: WebDavClient,
    private val kernel: KernelView,
    private val folders: Folders,
    private val now: () -> Long = System::nanoTime,
) {
    private class Question(val start: Start, val change: Long)

    /** What nobody has opened yet, by paths. */
    private val questions = HashMap<String, Question>()

    /** A program opens the file at [path] to read it. Returns what was asked for before that, and asks for more. */
    fun open(path: String): Start? {
        val next = folders.filesAfter(path) // For a large folder, this can take a while.
        val question = synchronized(this) {
            forgetOld()
            questions.remove(path).also { next.forEach(::askFor) }
        }
        return question?.takeUnless { kernel.hasChanged(path, it.change) }?.start
    }

    private fun askFor(path: String, last: Attributes) {
        // If the kernel still has this version, it does not read it again.
        if (last.size !in 1..Start.SIZE || kernel.cached(path) == last.etag) return
        if (path in questions || questions.size >= MAX) return
        val change = kernel.change
        questions[path] = Question(Start(client, path, last.size, now), change)
    }

    /** Forgets what is too old to be used. */
    @Synchronized
    fun forgetOld() {
        questions.values.removeIf { !it.start.isCurrent }
    }

    private companion object {
        /** At the same time. */
        const val MAX = 16
    }
}
