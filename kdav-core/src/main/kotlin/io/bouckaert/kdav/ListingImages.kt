package io.bouckaert.kdav

import io.bouckaert.kdav.storage.RESERVED_PREFIX
import io.bouckaert.kdav.storage.ResourcePath
import java.security.MessageDigest

/** The images on the page of a [Listing]. They have their own URLs, so that a browser needs to fetch them only once. */
internal object ListingImages {
    /** Every image is beneath this. It is not a resource itself, and no collection lists it. */
    val ROOT = ResourcePath(listOf(RESERVED_PREFIX + "images"))

    private val images = listOf(
        "archive", "audio", "document", "drive", "file", "folder", "picture", "program", "video", "web",
    ).associate { ROOT / "$it.webp" to lazy { load("images/$it.webp") } }

    fun find(path: ResourcePath): ListingImage? = images[path]?.value

    private fun load(name: String) = ListingImage(javaClass.getResourceAsStream(name)!!.use { it.readBytes() })
}

internal class ListingImage(val content: ByteArray) {
    /** Changes with the content, so that a new version of kdav can have other images. */
    val etag: String = "\"${MessageDigest.getInstance("SHA-256").digest(content).toHexString().take(ETAG_LENGTH)}\""

    private companion object {
        const val ETAG_LENGTH = 32
    }
}
