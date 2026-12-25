package io.bouckaert.kdav.storage.engine.part

import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.filesystem.Entry
import java.nio.file.Path

/** Keeps the members of collections in the order that clients want (RFC 3648). */
internal interface MemberOrdering {
    /** The members of [collection], in order if it is ordered. */
    fun membersOf(collection: Entry): List<Entry>

    /** Whether a new member of [collection] has to get a place in an order. */
    fun isOrdered(collection: Entry): Boolean

    /** Fails if [position] is not possible for what is to be at [target]. */
    fun requirePlace(target: Path, position: Position?, lockTokens: Set<String>)

    /**
     * Runs [add], which makes [member] the one at [target]. If its [parent] is ordered, it is first given its place:
     * if something goes wrong, a name in the order without a member does no harm, but the opposite would. The order is
     * put back if [add] fails, or if [isDone] says so. If the member was in the same collection before under another
     * name, that is [renamed].
     */
    fun <T> placing(
        parent: Entry,
        target: Path,
        member: Entry,
        position: Position?,
        renamed: String? = null,
        isDone: (T) -> Boolean = { true },
        add: () -> T,
    ): T

    /** Runs [update], which changes the content of [existing] but leaves it where it is, unless [position] is given. */
    fun <T> updating(existing: Entry, position: Position?, isDone: (T) -> Boolean = { true }, update: () -> T): T
}
