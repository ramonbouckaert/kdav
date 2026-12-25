package io.bouckaert.kdav.protocol.listing

import io.bouckaert.kdav.storage.RESERVED_PREFIX
import io.bouckaert.kdav.storage.ResourcePath
import io.ktor.http.ContentType
import io.ktor.http.defaultForFileExtension
import java.util.concurrent.ConcurrentHashMap

/** What `kdav-web` builds: the page of a [Listing], and its style, script and images with URLs of their own. */
internal object ListingFiles {
    /** Every one is beneath this. It is not a resource itself, and no collection lists it. */
    val ROOT = ResourcePath(listOf(RESERVED_PREFIX + "listing"))

    /** Where the build of `kdav-core` puts them among its resources. */
    private const val LOCATION = "/io/bouckaert/kdav/listing"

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

    private fun read(name: String): ByteArray? =
        javaClass.getResourceAsStream("$LOCATION/$name")?.use { it.readBytes() }
}
