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
 * have to wait for the server each time.
 *
 * This is only for folders that are known to be small, so that the list takes no longer than the answer for one file.
 * It is used for half a second, and not for what we have changed since.
 */
internal class Siblings(
    private val client: WebDavClient,
    private val kernel: KernelView,
    private val now: () -> Long = System::nanoTime,
) {
    private inner class Members(folder: String, isEmpty: Boolean = false) {
        private val time = now()
        val change = kernel.change
        val isCurrent get() = now() - time < CURRENT

        /** By their names, or null if the server does not say. Whoever needs this first asks for it. */
        val attributes: Map<String, Attributes>? by lazy { if (isEmpty) emptyMap() else ask(folder) }
    }

    private class Folder {
        var members: Members? = null

        /** When the kernel has last asked for something in it that was not known. */
        var asked: Long? = null
    }

    /** Those that are small. The one that was used last is at the end. */
    private val folders = object : LinkedHashMap<String, Folder>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Folder>) = size > MAX_FOLDERS
    }

    private fun ask(folder: String): Map<String, Attributes>? = try {
        HashMap<String, Attributes>().also { client.list(folder, withETags = true, it::put) }
    } catch (_: IOException) {
        null
    }

    /**
     * The attributes of what is at [path], or null if that has to be asked for. Fails if there is nothing. If there is
     * no list yet and this [mayAsk], it asks for one as soon as this is the second file in the folder within a second.
     */
    fun find(path: String, mayAsk: Boolean = true): Attributes? {
        if (path == "/") return null
        val folder = folderOf(path)
        val name = path.substringAfterLast('/')
        val members = synchronized(this) { membersFor(folder, mayAsk) } ?: return null
        val attributes = members.attributes ?: return null
        if (attributes.size > MAX_FILES) synchronized(this) { folders.remove(folder) }
        if (kernel.hasChanged(path, members.change)) return null
        // The server can find a file by several names, and the list has only one of them.
        return attributes[name] ?: if (attributes.keys.any { isSimilar(it, name) }) null else throw missing(path)
    }

    private fun membersFor(path: String, mayAsk: Boolean): Members? {
        val folder = folders[path] ?: return null
        folder.members?.takeIf { it.isCurrent }?.let { return it }
        if (!mayAsk) return null
        val before = folder.asked
        folder.asked = now()
        if (before == null || now() - before >= SOON) return null
        return Members(path).also { folder.members = it }
    }

    private fun isSimilar(one: String, other: String) = simple(one) == simple(other)

    private fun simple(name: String) = Normalizer.normalize(name, Normalizer.Form.NFKD).uppercase().lowercase()

    private fun missing(path: String) = StatusException(NOT_FOUND, "PROPFIND $path")

    /** There were [count] files in the [folder] just now. */
    @Synchronized
    fun counted(folder: String, count: Int) {
        if (count > MAX_FILES) folders.remove(folder) else folders.getOrPut(folder, ::Folder)
    }

    /** We have made this [folder], so there is nothing in it. */
    @Synchronized
    fun created(folder: String) {
        folders[folder] = Folder().apply { members = Members(folder, isEmpty = true) }
    }

    /** We have made, moved or deleted what is at [path]. That also changes the folder that it is in. */
    @Synchronized
    fun changed(path: String) {
        folders.keys.removeIf { it.isIn(path) }
        val folder = folderOf(path)
        if (folder != "/") folders[folderOf(folder)]?.members = null
    }

    private companion object {
        const val MAX_FOLDERS = 64

        /** In a folder. */
        const val MAX_FILES = 200
        const val NOT_FOUND = 404

        /** For how long a list can be used. */
        val CURRENT = Duration.ofMillis(500).toNanos()

        /** How soon somebody has to ask again. */
        val SOON = Duration.ofSeconds(1).toNanos()
    }
}
