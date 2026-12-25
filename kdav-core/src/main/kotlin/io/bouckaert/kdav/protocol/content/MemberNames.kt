package io.bouckaert.kdav.protocol.content

import io.ktor.http.URLDecodeException
import io.ktor.http.decodeURLPart
import java.util.UUID

/** ZFS allows 255 bytes. This leaves room for a suffix. */
private const val MAX_NAME_BYTES = 200
private const val MAX_EXTENSION_LENGTH = 16
private const val MAX_NUMBER = 99

/**
 * Names to try for a new member, best first. [slug] is the client's suggestion, in the `Slug` header that RFC
 * 5023 section 9.7 defines.
 */
internal fun memberNames(slug: String?): Sequence<String> = sequence {
    val name = slug?.let { decode(it) }.orEmpty().map { if (it == '/' || it.isISOControl()) '-' else it }
        .joinToString("")
        .trim { it == '.' || it.isWhitespace() } // a leading dot would hide the file
    if (name.isNotEmpty()) {
        val dot = name.lastIndexOf('.')
        val extension = if (dot > 0 && name.length - dot <= MAX_EXTENSION_LENGTH) name.substring(dot) else ""
        val base = name.removeSuffix(extension).takeBytes(MAX_NAME_BYTES - extension.toByteArray().size)
        yield(base + extension)
        for (number in 2..MAX_NUMBER) yield("$base-$number$extension")
        while (true) yield("$base-${UUID.randomUUID()}$extension")
    }
    while (true) yield(UUID.randomUUID().toString())
}

private fun decode(slug: String): String = try {
    slug.decodeURLPart()
} catch (_: URLDecodeException) {
    slug // not encoded, as it should have been
}

/** The start of the string, without splitting a character. */
private fun String.takeBytes(max: Int): String {
    var end = minOf(length, max)
    while (end > 0 && (this[end - 1].isHighSurrogate() || substring(0, end).toByteArray().size > max)) end--
    return substring(0, end)
}
