package io.bouckaert.kdav

import io.bouckaert.kdav.storage.RESERVED_PREFIX
import io.bouckaert.kdav.storage.ResourcePath
import io.ktor.http.ContentType
import io.ktor.http.defaultForFileExtension
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** What `kdav-web` builds: the page of a [Listing], and its style, script and images with URLs of their own. */
internal object ListingFiles {
    /** Every one is beneath this. It is not a resource itself, and no collection lists it. */
    val ROOT = ResourcePath(listOf(RESERVED_PREFIX + "listing"))

    private val folder = ROOT / "assets"
    private val fileName = Regex("""[\w-]+\.(css|js|webp)""")
    private val files = ConcurrentHashMap<String, ListingFile>()

    /** The URLs in it are relative to [ROOT]. */
    val page: String by lazy { read("index.html")!!.decodeToString() }

    fun find(path: ResourcePath): ListingFile? {
        val name = path.segments.last()
        val (extension) = fileName.matchEntire(name)?.destructured ?: return null
        if (path != folder / name) return null
        return files[name] ?: read("assets/$name")
            ?.let { ListingFile(it, ContentType.defaultForFileExtension(extension)) }
            ?.also { files[name] = it }
    }

    private fun read(name: String): ByteArray? = javaClass.getResourceAsStream("listing/$name")?.use { it.readBytes() }
}

internal class ListingFile(val content: ByteArray, val type: ContentType) {
    val etag: String = "\"${MessageDigest.getInstance("SHA-256").digest(content).toHexString().take(ETAG_LENGTH)}\""

    companion object {
        /** For a year, without asking again: the name of a file changes with its content. */
        const val CACHING = "max-age=31536000, immutable"

        private const val ETAG_LENGTH = 32
    }
}
