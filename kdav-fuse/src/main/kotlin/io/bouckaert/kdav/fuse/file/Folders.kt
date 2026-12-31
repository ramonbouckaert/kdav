package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.client.isIn
import java.util.WeakHashMap
import kotlin.concurrent.thread

/**
 * Asks the server what is in folders. Each list has a thread of its own that reads it, so that programs get the first
 * files while the rest arrives, and a program that is slow does not hold up the server.
 */
internal class Folders(private val client: WebDavClient, private val now: () -> Long = System::nanoTime) {
    /** Those that somebody still has. */
    private val lists = WeakHashMap<Listing, Unit>()

    /** What is in the folder at [path]. This does not wait. We have changed nothing since that [change]. */
    fun list(path: String, change: Long): Listing {
        val listing = Listing(path, change, now)
        thread(isDaemon = true, name = "list") { listing.fill { found -> client.list(path, found) } }
        synchronized(lists) { lists[listing] = Unit }
        return listing
    }

    /** Waits for the lists of the [folder] and what is in it. The server cannot go on with them if that is moved. */
    fun await(folder: String) =
        synchronized(lists) { lists.keys.filter { it.path.isIn(folder) } }.forEach { it.awaitEnd() }
}
