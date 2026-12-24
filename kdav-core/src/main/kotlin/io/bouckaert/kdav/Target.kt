package io.bouckaert.kdav

import io.bouckaert.kdav.storage.ResourcePath
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLDecodeException
import io.ktor.http.decodeURLPart
import io.ktor.http.encodeURLPathPart
import java.net.URI
import java.net.URISyntaxException

/** What a URL refers to. [prefix] is the encoded URL path of the store's root, without a trailing slash. */
internal class Target(private val prefix: String, val path: ResourcePath, val hasTrailingSlash: Boolean) {
    fun href(path: ResourcePath, isCollection: Boolean): String = buildString {
        append(prefix)
        path.segments.forEach { append('/').append(it.encodeURLPathPart()) }
        if (isCollection) append('/')
    }

    fun withoutTrailingSlash(): Target = Target(prefix, path, false)

    fun member(name: String): Target = Target(prefix, path / name, false)

    /**
     * What a Simple-ref (RFC 4918 section 8.3) in a request header refers to, or null if that is outside
     * this WebDAV tree. [host] is the server's own host and port, as the client sees it.
     */
    fun resolve(reference: String, host: String): Target? {
        val uri = try {
            URI(reference)
        } catch (_: URISyntaxException) {
            throw DavException(HttpStatusCode.BadRequest)
        }
        val authority = uri.rawAuthority
        val isSimpleRef = uri.rawPath?.startsWith('/') == true && uri.rawFragment == null &&
            (uri.scheme == null) == (authority == null) && reference.all { it in '!'..'~' }
        if (!isSimpleRef) throw DavException(HttpStatusCode.BadRequest)
        if (authority != null && !isSameServer(authority, host)) return null

        val segments = segments(uri.rawPath)
        val root = segments(prefix)
        if (segments.take(root.size) != root) return null
        return Target(prefix, resourcePath(segments.drop(root.size)), uri.rawPath.endsWith('/'))
    }
}

internal fun resourcePath(segments: List<String>): ResourcePath = try {
    ResourcePath(segments)
} catch (_: IllegalArgumentException) {
    throw DavException(HttpStatusCode.BadRequest)
}

private fun segments(path: String): List<String> = try {
    path.split('/').filter { it.isNotEmpty() }.map { it.decodeURLPart() }
} catch (_: URLDecodeException) {
    throw DavException(HttpStatusCode.BadRequest)
}

private val defaultPort = Regex(":(80|443)?$")

/** HTTP and HTTPS count as the same server, because a proxy in front of kdav may be handling HTTPS. */
internal fun isSameServer(authority: String, host: String): Boolean =
    authority.withoutDefaultPort() == host.withoutDefaultPort()

private fun String.withoutDefaultPort() = substringAfterLast('@').lowercase().replace(defaultPort, "")
