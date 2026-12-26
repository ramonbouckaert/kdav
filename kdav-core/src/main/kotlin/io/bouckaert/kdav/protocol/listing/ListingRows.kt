package io.bouckaert.kdav.protocol.listing

import java.nio.ByteBuffer
import java.security.MessageDigest

/** The rows of a [Listing], each as HTML without end tags. */
internal class ListingRows(private val rows: List<String>) {
    /** Stands for each row, to compare it with those of other versions. */
    val hashes: LongArray

    /** Tells lists apart that are different in any way. The page has it too, without the quotes. */
    val version: String

    init {
        val digest = MessageDigest.getInstance("SHA-256")
        val all = MessageDigest.getInstance("SHA-256")
        hashes = LongArray(rows.size) {
            val hash = digest.digest(rows[it].toByteArray())
            all.update(hash)
            ByteBuffer.wrap(hash).getLong()
        }
        version = all.digest().toHexString().take(VERSION_LENGTH)
    }

    val etag: String get() = "\"$version\""

    fun writeTo(out: Appendable) {
        for (row in rows) out.append(row)
    }

    /**
     * Writes only the rows that a list with these [known] hashes does not have. In place of the others, there are rows
     * like `<tr data-keep=3-17>`, for those from number 3 to number 17 of that list. The first has the number 0.
     */
    fun writeChangesTo(out: Appendable, known: LongArray) {
        val places = HashMap<Long, Int>()
        known.forEachIndexed { place, hash -> places[hash] = place }
        var index = 0
        while (index < rows.size) {
            val first = places[hashes[index]]
            if (first == null) {
                out.append(rows[index++])
                continue
            }
            var last = first
            index++
            while (index < rows.size && last + 1 < known.size && hashes[index] == known[last + 1]) {
                last++
                index++
            }
            out.append("<tr data-keep=$first-$last>")
        }
    }

    private companion object {
        const val VERSION_LENGTH = 32
    }
}
