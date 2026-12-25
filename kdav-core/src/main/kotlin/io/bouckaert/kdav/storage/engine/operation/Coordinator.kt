package io.bouckaert.kdav.storage.engine.operation

import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.filesystem.Entry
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
        changeFound(files.existing(path), block)

    /** Runs a change to what was [found] earlier, given its present state. Fails if it has been replaced since. */
    inline fun <T> changeFound(found: Entry, block: (current: Entry) -> T): T =
        change(found) { block(files.present(found)) }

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

    inline fun <T> hold(entries: List<Entry>, block: () -> T): T {
        val held = mutexes.of(entries)
        held.forEach { it.lock() }
        try {
            return block()
        } finally {
            held.forEach { it.unlock() }
        }
    }
}
