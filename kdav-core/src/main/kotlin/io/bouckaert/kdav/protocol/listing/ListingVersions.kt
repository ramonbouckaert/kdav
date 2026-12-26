package io.bouckaert.kdav.protocol.listing

/**
 * Remembers which rows there were in the lists that were sent last, so that a page that has one of them needs only what
 * is different now. If one is forgotten, that page gets the whole list. It takes up about 8 bytes for each row, and
 * [capacity] is how many rows there can be in all lists together.
 */
internal class ListingVersions(private val capacity: Int = 1_000_000) {
    /** By their versions. Those that were not needed for the longest time come first. */
    private val lists = LinkedHashMap<String, LongArray>(16, 0.75f, true)
    private var total = 0

    /** The hashes of the rows in the list with this [version], if it is still there. */
    @Synchronized
    fun find(version: String): LongArray? = lists[version]

    @Synchronized
    fun remember(rows: ListingRows) {
        if (rows.hashes.cost > capacity) return // or it would take the place of all others
        if (lists.put(rows.version, rows.hashes) == null) total += rows.hashes.cost
        val oldest = lists.values.iterator()
        while (total > capacity) {
            total -= oldest.next().cost
            oldest.remove()
        }
    }

    /** Even an empty list takes up some memory. */
    private val LongArray.cost: Int get() = size + ENTRY

    private companion object {
        const val ENTRY = 32
    }
}
