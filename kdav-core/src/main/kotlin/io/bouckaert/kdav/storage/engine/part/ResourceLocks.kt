package io.bouckaert.kdav.storage.engine.part

import io.bouckaert.kdav.storage.Lock
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.metadata.Metadata

/** Knows which locks cover what, and whether a request may change that (RFC 4918 section 7). */
internal interface ResourceLocks {
    /** Every lock that covers [entry]. The [inherited] ones can be given if they are known already. */
    fun on(entry: Entry, inherited: List<Lock> = inheritedBy(entry)): List<Lock>

    /** The same if what is [recorded] about [entry] has been read already. */
    fun on(entry: Entry, inherited: List<Lock>, recorded: Metadata): List<Lock>

    /** The locks that protect the path of [entry], and not only the file there (RFC 5842 section 9). */
    fun at(entry: Entry): List<Lock>

    /** The locks that [entry] has because of the collections above it. */
    fun inheritedBy(entry: Entry): List<Lock>

    /** The locks on the collections that [entry] is in by way of its other paths, except those within [ignored]. */
    fun onOtherPathsOf(entry: Entry, ignored: ResourcePath): List<Lock>

    /** The locks that everything in [collection] has because of that. */
    fun passedOnBy(collection: Entry): List<Lock> = on(collection).filter { it.isInfinite }

    /** Fails unless [tokens] include one for a lock that covers [entry], if there are any. */
    fun requireToken(entry: Entry, tokens: Set<String>)

    /** Fails unless [tokens] include one for any of [locks], which cover [path], if there are any. */
    fun requireToken(locks: List<Lock>, path: ResourcePath, tokens: Set<String>)

    /** Fails unless [tokens] include one for a lock that protects [path], where [entry] is, if there are any. */
    fun requirePathToken(entry: Entry, path: ResourcePath, tokens: Set<String>) =
        requireToken(at(entry), path, tokens)
}
