package io.bouckaert.kdav.fuse.client

import java.net.URI
import java.net.URLDecoder

/** Where files are on the server. A path starts with a slash, and `/` is the folder at the URL [root]. */
internal class ResourceUrls(root: URI) {
    private val start = root.toString().trimEnd('/')
    private val scheme = root.scheme
    private val server = origin.find(start)?.value.orEmpty()

    /** The names in the path of [root]. */
    private val names = names(start.removePrefix(server)).map(::decode)

    /** The URL of what is at a [path]. That of a folder ends with a slash. */
    fun of(path: String, isFolder: Boolean = false): URI =
        URI.create(start + encode(path) + if (isFolder && !path.endsWith('/')) "/" else "")

    /**
     * The name of what the server calls [href], in the folder at [path]. Null for the folder itself, and for anything
     * that cannot be a name in it, because that could lead out of the folder.
     */
    fun nameIn(path: String, href: String): String? {
        val inHref = names(href.replace(origin, ""))
        // Only counted, because on some datasets the server finds a folder by more than one name.
        if (inHref.size != names.size + names(path).size + 1) return null
        return decode(inHref.last()).takeIf { it.isPossible }
    }

    /**
     * The path of what the server calls [href], if that is something above the one at [path]. Only the number of names
     * matters here too.
     */
    fun ancestorAt(path: String, href: String): String? {
        val count = names(href.replace(origin, "")).size - names.size
        val inPath = names(path)
        return if (count in inPath.indices) "/" + inPath.take(count).joinToString("/") else null
    }

    /** The path of what the server calls [href], or null if there cannot be such a path. */
    fun pathOf(href: String): String? {
        val inHref = names(href.replace(origin, "")).map(::decode)
        val inRoot = inHref.drop(names.size)
        if (inHref.take(names.size) != names || !inRoot.all { it.isPossible }) return null
        return "/" + inRoot.joinToString("/")
    }

    /** Whether [href], which the server says about the folder at [path], is that folder itself. */
    fun isAt(path: String, href: String): Boolean =
        names(href.replace(origin, "")).size == names.size + names(path).size

    /**
     * Where the link at [path] leads, if the server says [href]. That can also be a whole URL. If it is one of ours,
     * it becomes a path from the link, and otherwise it stays, although nothing can follow it.
     */
    fun linkTarget(path: String, href: String): String {
        val otherServer = origin.find(href)?.value
        val fromRoot = href.replace(origin, "")
        if (otherServer == null && !href.startsWith('/')) return decode(href)
        val inHref = names(fromRoot).map(::decode)
        if (otherServer != null && !isOurs(otherServer) || inHref.take(names.size) != names) return href
        val up = "../".repeat(names(path).size - 1)
        return (up + inHref.drop(names.size).joinToString("/")).ifEmpty { "." }
    }

    /** Whether this [other] start of a URL is that of our server, although it can be written differently. */
    private fun isOurs(other: String) = normalized(other) == normalized(server)

    /** With a scheme, without its usual port, and in lower case (RFC 3986 section 6.2.2.1 and 6.2.3). */
    private fun normalized(origin: String): String {
        val whole = (if (origin.startsWith("//")) "$scheme:$origin" else origin).lowercase()
        val usualPort = if (whole.startsWith("https:")) ":443" else ":80"
        return whole.removeSuffix(usualPort).removeSuffix(":")
    }

    /** What to tell the server about a link to [target], or null if it cannot have that. */
    fun linkReference(target: String): String? = if (target.startsWith('/')) null else encode(target)

    private companion object {
        const val UNRESERVED = "-._~/"

        /** The part of a URL that names the server. It can be without the scheme. */
        val origin = Regex("^([a-z][a-z0-9+.-]*:)?//[^/]*", RegexOption.IGNORE_CASE)

        /** How many bytes Linux allows in a name. */
        const val MAX_NAME = 255

        /** Whether a file can have this name, which cannot lead anywhere else then. */
        val String.isPossible
            get() = this != "." && this != ".." && '/' !in this && '\u0000' !in this && toByteArray().size <= MAX_NAME

        fun names(path: String): List<String> = path.split('/').filter { it.isNotEmpty() }

        /** Escapes everything special. Java's own classes would change some names, or leave characters as they are. */
        fun encode(path: String): String = buildString(path.length) {
            for (byte in path.toByteArray()) {
                val char = byte.toInt().toChar()
                if (char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in UNRESERVED) append(char)
                else append('%').append(byte.toHexString(HexFormat.UpperCase))
            }
        }

        /** What cannot be decoded stays as it is. */
        fun decode(text: String): String = try {
            URLDecoder.decode(text.replace("+", "%2B"), Charsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            text
        }
    }
}
