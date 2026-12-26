package io.bouckaert.kdav.protocol.listing

import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * Writes the rows of a list one after the other, and at the end a row like `<tr data-version=1f...>`, which tells lists
 * apart that are different in any way.
 *
 * If the client has a list with these [known] hashes, it gets only the rows that are not in there. In place of the
 * others, there are rows like `<tr data-keep=3-17>`, for those from number 3 to number 17 of that list. The first one
 * has the number 0.
 */
internal class ListingRows(private val known: LongArray?) {
    private val digest = MessageDigest.getInstance("SHA-256")
    private val all = MessageDigest.getInstance("SHA-256")
    private val places = HashMap<Long, Int>().apply { known?.forEachIndexed { place, hash -> put(hash, place) } }

    /** The rows of the client's list that come next and that nothing has been written for yet. */
    private var kept: IntRange? = null
    private var hashes = LongArray(64)
    private var count = 0

    /** Writes a [row], which is HTML without end tags. */
    fun add(row: String, out: Appendable) {
        val whole = digest.digest(row.toByteArray())
        all.update(whole)
        val hash = ByteBuffer.wrap(whole).getLong()
        if (count == hashes.size) hashes = hashes.copyOf(2 * count)
        hashes[count++] = hash

        val place = places[hash]
        val previous = kept
        if (place != null && previous?.last == place - 1) {
            kept = previous.first..place
            return
        }
        writeKept(out)
        if (place == null) out.append(row) else kept = place..place
    }

    /** Writes what is left, and remembers this list in [versions]. */
    fun finish(out: Appendable, versions: ListingVersions) {
        writeKept(out)
        val version = all.digest().toHexString().take(VERSION_LENGTH)
        versions.remember(version, hashes.copyOf(count))
        out.append("<tr data-version=$version>")
    }

    private fun writeKept(out: Appendable) {
        kept?.let { out.append("<tr data-keep=${it.first}-${it.last}>") }
        kept = null
    }

    private companion object {
        const val VERSION_LENGTH = 32
    }
}
