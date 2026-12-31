package io.bouckaert.kdav.fuse.file

/** What is there from [position] on, like for one question of the kernel. */
internal fun Listing.entriesFrom(position: Long): List<Entries.Entry> =
    buildList { forEachFrom(position) { add(it) } }

/** Everything in the folder, for which this waits. */
internal fun Listing.allEntries(): List<Entries.Entry> = buildList {
    do {
        val next = entriesFrom(lastOrNull()?.next ?: 0)
        addAll(next)
    } while (next.isNotEmpty())
}
