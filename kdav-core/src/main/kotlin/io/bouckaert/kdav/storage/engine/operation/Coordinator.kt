package io.bouckaert.kdav.storage.engine.operation

import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.filesystem.Entry
import java.util.concurrent.locks.ReentrantLock
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.withLock
import kotlin.concurrent.write

/**
 * Runs changes while others that would get in their way are held off. A change has to name all that it affects in one
 * call, and must not be run inside another one: always holding everything in the same order prevents deadlock.
 */
internal class Coordinator(private val files: ResourceFiles, private val mutexes: Mutexes) {
    /** Runs a change to [entries] with other changes to them, and to WebDAV locks, held off. */
    inline fun <T> change(entries: List<Entry>, block: () -> T): T = mutexes.changes.read { hold(entries, block) }

    inline fun <T> change(entry: Entry, block: () -> T): T = change(listOf(entry), block)

    /** Runs a change to the resource at [path], given its state while others are held off. */
    inline fun <T> change(path: ResourcePath, block: (current: Entry) -> T): T =
        mutexes.changes.read { hold(path, block) }

    /** Runs a change to everything that [look] finds. If that has changed by the time it is held, this looks again. */
    inline fun <A : Affected, T> changeAffected(look: () -> A, block: (A) -> T): T {
        while (true) {
            val found = look()
            change(found.entries) {
                val held = look()
                if (held.isSameAs(found)) return block(held)
            }
        }
    }

    /** Runs a change to WebDAV locks with all changes to resources held off. */
    inline fun <T> changeLocks(block: () -> T): T = mutexes.changes.write(block)

    /** Runs [block], which records a path of a file. Unlike the others, this can be a part of any change. */
    inline fun <T> record(block: () -> T): T = mutexes.recording.withLock(block)

    /** Runs [block] with changes to [entry] held off. It must not change anything. */
    inline fun <T> hold(entry: Entry, block: () -> T): T = hold(listOf(entry), block)

    /**
     * The same for the resource at [path], given its state. If something else has taken its place by the time it is
     * held, this looks again.
     */
    inline fun <T> hold(path: ResourcePath, block: (current: Entry) -> T): T {
        while (true) {
            val found = files.existing(path)
            hold(found) {
                val current = files.existing(found.path)
                if (current.isSameFile(found)) return block(current)
            }
        }
    }

    inline fun <T> hold(entries: List<Entry>, block: () -> T): T {
        val held = mutexes.of(entries)
        held.forEach { it.lock() }
        try {
            return block()
        } finally {
            held.forEach { it.unlock() }
        }
    }

    /** Everything that a change affects, as it was when it was looked at. */
    interface Affected {
        val entries: List<Entry>

        /** Whether [other] has the same files and directories. */
        fun isSameAs(other: Affected): Boolean =
            entries.size == other.entries.size && entries.zip(other.entries).all { (a, b) -> a.isSameFile(b) }
    }

    /** What everybody who uses a store has to hold while they change something. [Coordinator] does that. */
    class Mutexes {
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
            entries.map { (it.inode xor it.device).hashCode().mod(stripes.size) }.distinct().sorted()
                .map { stripes[it] }
    }
}
