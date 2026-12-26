package io.bouckaert.kdav.protocol.listing

import java.nio.ByteBuffer
import java.security.MessageDigest

/** The rows of a [Listing], each as a line of HTML. */
internal class ListingRows(private val lines: List<String>) {
    /** Stands for each row, to compare it with those of other versions. */
    val hashes: LongArray

    /** Tells lists apart that are different in any way. The page has it too, without the quotes. */
    val version: String

    init {
        val digest = MessageDigest.getInstance("SHA-256")
        val all = MessageDigest.getInstance("SHA-256")
        hashes = LongArray(lines.size) {
            val hash = digest.digest(lines[it].toByteArray())
            all.update(hash)
            ByteBuffer.wrap(hash).getLong()
        }
        version = all.digest().toHexString().take(VERSION_LENGTH)
    }

    val etag: String get() = "\"$version\""

    fun writeTo(out: Appendable) {
        for (line in lines) out.append(line)
    }

    /**
     * Writes only the rows that a list with these [known] hashes does not have. In place of the others, there are rows
     * like `<tr data-keep="3-17">`, for those from number 3 to number 17 of that list. The first has the number 0.
     */
    fun writeChangesTo(out: Appendable, known: LongArray) {
        val places = HashMap<Long, Int>()
        known.forEachIndexed { place, hash -> places[hash] = place }
        var index = 0
        while (index < lines.size) {
            val first = places[hashes[index]]
            if (first == null) {
                out.append(lines[index++])
                continue
            }
            var last = first
            index++
            while (index < lines.size && last + 1 < known.size && hashes[index] == known[last + 1]) {
                last++
                index++
            }
            out.append("<tr data-keep=\"$first-$last\"></tr>\n")
        }
    }

    private companion object {
        const val VERSION_LENGTH = 32
    }
}
