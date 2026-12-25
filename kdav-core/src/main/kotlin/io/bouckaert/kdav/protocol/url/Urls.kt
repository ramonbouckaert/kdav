package io.bouckaert.kdav.protocol.url

import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.http.isSameServer
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.uri.UriReference
import io.ktor.http.URLDecodeException
import io.ktor.http.decodeURLPart
import io.ktor.http.encodeURLPathPart
import java.net.URI
import java.net.URISyntaxException

/**
 * The URLs of a WebDAV tree, as one client sees them. It uses [scheme] and [host], which can include a port, to reach
 * this server. [prefix] is the encoded URL path of the store's root, without a trailing slash.
 */
internal class Urls(private val scheme: String, private val host: String, private val prefix: String) {
    /** The start of the absolute URL of anything on this server. */
    val server: String
        get() {
            val url = "$scheme://$host"
            val isLegal = host.none { it in "/?#" } && UriReference.parse(url) != null
            return if (isLegal) url else badRequest() // RFC 9112 section 3.2
        }

    fun href(path: ResourcePath, isCollection: Boolean): String = buildString {
        append(prefix)
        path.segments.forEach { append('/').append(it.encodeURLPathPart()) }
        if (isCollection) append('/')
    }

    /**
     * What a Simple-ref (RFC 4918 section 8.3) in a request refers to, or null if that is outside this WebDAV tree.
     * Anything that is not a Simple-ref makes it a bad request.
     */
    fun resolve(reference: String): Target? {
        val uri = try {
            URI(reference)
        } catch (_: URISyntaxException) {
            badRequest()
        }
        val authority = uri.rawAuthority
        val isSimpleRef = uri.rawPath?.startsWith('/') == true && uri.rawFragment == null &&
            (uri.scheme == null) == (authority == null) && reference.all { it in '!'..'~' }
        if (!isSimpleRef) badRequest()
        if (authority != null && !isSameServer(authority, host)) return null

        val segments = segments(uri.rawPath)
        val root = segments(prefix)
        if (segments.take(root.size) != root) return null
        return Target(resourcePath(segments.drop(root.size)), uri.rawPath.endsWith('/'))
    }

    /** Like [resolve], but null too for anything that is not a Simple-ref. */
    fun resolveIfValid(reference: String): Target? = try {
        resolve(reference)
    } catch (_: DavException) {
        null
    }

    private companion object {
        fun segments(path: String): List<String> = try {
            path.split('/').filter { it.isNotEmpty() }.map { it.decodeURLPart() }
        } catch (_: URLDecodeException) {
            badRequest()
        }

        fun resourcePath(segments: List<String>): ResourcePath = try {
            ResourcePath(segments)
        } catch (_: IllegalArgumentException) {
            badRequest()
        }
    }
}
