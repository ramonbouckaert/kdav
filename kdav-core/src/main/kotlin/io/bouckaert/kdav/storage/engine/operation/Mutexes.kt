package io.bouckaert.kdav.storage.engine.operation

import io.bouckaert.kdav.storage.filesystem.Entry
import java.util.concurrent.locks.ReentrantLock
import java.util.concurrent.locks.ReentrantReadWriteLock

/** What everybody who uses a store has to hold while they change something. [Coordinator] does that. */
internal class Mutexes {
    /** Striped by inode, so all hard links to a file share a lock. */
    private val stripes = Array(64) { ReentrantLock() }

    /**
     * Held for reading during any change to a resource, and for writing while WebDAV locks change. Without
     * it, a lock could be granted between a change being allowed and being made.
     */
    val changes = ReentrantReadWriteLock()

    /** Held while a binding is recorded. Nothing else is locked while it is, so it cannot cause a deadlock. */
    val recording = ReentrantLock()

    /** The ones to hold for [entries]. They are always in the same order, which prevents deadlock. */
    fun of(entries: List<Entry>): List<ReentrantLock> =
        entries.map { (it.inode xor it.device).hashCode().mod(stripes.size) }.distinct().sorted().map { stripes[it] }
}
