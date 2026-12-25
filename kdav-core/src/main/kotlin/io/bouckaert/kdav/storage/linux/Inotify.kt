package io.bouckaert.kdav.storage.linux

import io.bouckaert.kdav.storage.SystemUser
import io.bouckaert.kdav.storage.filesystem.DirectoryWatcher
import java.nio.file.FileSystems
import java.nio.file.Path
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import java.nio.file.StandardWatchEventKinds.ENTRY_DELETE
import java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY
import java.nio.file.WatchKey
import java.nio.file.WatchService
import kotlin.concurrent.thread

/**
 * Watches directories with Java's [WatchService], which uses inotify. Linux allows a user only a few of those, so there
 * is one for the whole process.
 */
internal object Inotify : DirectoryWatcher {
    private class Listener(val onChange: (String?) -> Unit)

    /** Who wants to know about which directory. A directory that is watched already has the same key again. */
    private val listeners = HashMap<WatchKey, MutableSet<Listener>>()

    /**
     * Java opens directories on a thread that it starts for this. A new thread has the identity of the one that starts
     * it, so that must not be a user's.
     */
    private val service: WatchService by lazy {
        ThreadUser.run(SystemUser.process) {
            FileSystems.getDefault().newWatchService().also { service ->
                thread(isDaemon = true, name = "kdav-inotify") { while (true) report(service.take()) }
            }
        }
    }

    override fun watch(directory: Path, onChange: (name: String?) -> Unit): AutoCloseable {
        val listener = Listener(onChange)
        val key = synchronized(listeners) {
            directory.register(service, ENTRY_CREATE, ENTRY_DELETE, ENTRY_MODIFY)
                .also { listeners.getOrPut(it, ::mutableSetOf) += listener }
        }
        return AutoCloseable { stop(key, listener) }
    }

    private fun stop(key: WatchKey, listener: Listener) = synchronized(listeners) {
        val others = listeners[key]
        if (others != null && others.remove(listener) && others.isEmpty()) {
            listeners -= key
            key.cancel()
        }
    }

    private fun report(key: WatchKey) {
        // Without a name, it is the directory itself, or there was too much to remember.
        val names = key.pollEvents().map { it.context()?.toString() }.distinct()
        val isGone = !key.reset()
        val interested = synchronized(listeners) {
            (if (isGone) listeners.remove(key) else listeners[key]).orEmpty().toList()
        }
        for (listener in interested) {
            names.forEach(listener.onChange)
            if (isGone) listener.onChange(null)
        }
    }
}
