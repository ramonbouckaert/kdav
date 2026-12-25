package io.bouckaert.kdav.protocol.listing

import io.ktor.http.ContentType
import java.security.MessageDigest

/** A style, script or image of the page for collections. */
internal class ListingFile(val content: ByteArray, val type: ContentType) {
    val etag: String = "\"${MessageDigest.getInstance("SHA-256").digest(content).toHexString().take(ETAG_LENGTH)}\""

    companion object {
        /** For a year, without asking again: the name of a file changes with its content. */
        const val CACHING = "max-age=31536000, immutable"

        private const val ETAG_LENGTH = 32
    }
}
