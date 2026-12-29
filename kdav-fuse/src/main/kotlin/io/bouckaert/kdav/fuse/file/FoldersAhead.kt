package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.client.folderOf
import io.bouckaert.kdav.fuse.client.isIn
import java.time.Duration

/**
 * Asks for all folders on the way to a file at the same time. The kernel knows each of them for only a second. After
 * that, it asks for one after the other, and would have to wait for the server each time.
 *
 * It does not say where it is going, so this guesses that it is the folder that was used last. The answers are not kept
 * for later. The kernel gets each of them once, when it asks for that folder, which it does at once if the guess was
 * right.
 *
 * Somebody who looks through folders often goes to one that is next to the last one. File managers also look for a few
 * names in the first folder each time. So for these two, this rather wants to [list] what is in them, which takes no
 * longer if that is not much.
 */
internal class FoldersAhead(
    private val client: WebDavClient,
    /** Asks for everything in a folder, and does not wait. False if it is not worth it. */
    private val list: (folder: String) -> Boolean = { false },
    private val now: () -> Long = System::nanoTime,
) {
    /** What the kernel has not asked for yet, by paths. */
    private val questions = EarlyQuestions<EarlyAnswer<Attributes>> { it.isCurrent }

    /** When folders were used. */
    private val used = LastUsed<Long>(MAX_FOLDERS)

    /**
     * The attributes of what is at [path], which the kernel asks for. Something else may [know] them already, and
     * otherwise this will [ask] the server.
     */
    fun find(
        path: String,
        know: () -> Attributes? = { null },
        ask: () -> Attributes = { client.find(path) },
    ): Attributes {
        val question = synchronized(this) { questions.take(path)?.takeIf { it.isCurrent } }
        val attributes = question?.awaitOrNull() ?: know() ?: run {
            askBelow(path)
            ask()
        }
        if (attributes.isFolder) used(path)
        return attributes
    }

    @Synchronized
    private fun askBelow(path: String) {
        questions.forgetOld()
        val way = wayFrom(path)
        for (folder in way) {
            val parent = folderOf(folder)
            val isListed = (parent == "/" || folder == way.last()) && list(parent)
            if (!isListed) questions.ask(folder) { EarlyAnswer(now) { client.startFinding(folder) } }
        }
    }

    /** The next folders on the way from [path] to the one in it that was used last. */
    private fun wayFrom(path: String): List<String> {
        val start = path.trimEnd('/')
        val last = used.sequencedEntrySet().reversed().asSequence()
            .takeWhile { now() - it.value < REMEMBERED }
            .firstOrNull { it.key != path && it.key.isIn(start) } ?: return emptyList()
        return generateSequence(last.key) { it.substringBeforeLast('/') }.takeWhile { it != start }.toList()
            .asReversed().take(MAX_QUESTIONS)
    }

    @Synchronized
    fun used(folder: String) {
        used[folder] = now()
    }

    /** We have made, moved or deleted what is at [path]. That also changes the folder that it is in. */
    @Synchronized
    fun changed(path: String) {
        val parent = folderOf(path)
        questions.forget { it == parent || it.isIn(path) }
        used.keys.removeIf { it.isIn(path) }
    }

    private companion object {
        const val MAX_FOLDERS = 256

        /** At the same time. In a deeper folder, there are more of them when the kernel has come that far. */
        const val MAX_QUESTIONS = 16

        /** After this, a program that only looks at the first folder does not cause requests for others anymore. */
        val REMEMBERED = Duration.ofMinutes(10).toNanos()
    }
}
