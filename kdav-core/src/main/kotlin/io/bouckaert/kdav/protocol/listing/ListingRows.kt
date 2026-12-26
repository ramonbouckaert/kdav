package io.bouckaert.kdav.protocol.listing

import java.security.MessageDigest

/** The rows of a [Listing], each as a line of HTML. */
internal class ListingRows(private val lines: List<String>) {
    /** Tells lists apart that are different in any way. The page has it too, without the quotes. */
    val version: String = MessageDigest.getInstance("SHA-256")
        .apply { for (line in lines) update(line.toByteArray()) }
        .digest().toHexString().take(VERSION_LENGTH)

    val etag: String get() = "\"$version\""

    fun writeTo(out: Appendable) {
        for (line in lines) out.append(line)
    }

    private companion object {
        const val VERSION_LENGTH = 32
    }
}
