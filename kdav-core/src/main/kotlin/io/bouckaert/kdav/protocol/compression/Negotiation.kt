package io.bouckaert.kdav.protocol.compression

import io.bouckaert.kdav.compression.Coding
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header

/** In bytes. Less than this fits into one packet anyway. */
private const val WORTH_IT = 1024

/** What is not text by its type, but becomes much smaller too. */
private val compressible = setOf(
    "application/ecmascript", "application/javascript", "application/json", "application/postscript",
    "application/rtf", "application/sql", "application/toml", "application/vnd.ms-fontobject", "application/wasm",
    "application/x-javascript", "application/x-ndjson", "application/x-sh", "application/x-tar", "application/x-tex",
    "application/xml", "application/yaml", "font/otf", "font/ttf", "image/bmp", "image/x-ms-bmp",
)

/** Most images, sounds, films and documents are already compressed, and doing that again would be in vain. */
private val ContentType.isCompressible: Boolean
    get() {
        val type = "$contentType/$contentSubtype".lowercase()
        return type.startsWith("text/") || type.endsWith("+xml") || type.endsWith("+json") || type in compressible
    }

/**
 * Whether [size] bytes of this type are worth compressing for `kdav-fuse`. It reads many files whose type nobody knows,
 * and most of them are.
 */
internal fun ContentType.isWorthCompressing(size: Long): Boolean =
    size >= WORTH_IT && (isCompressible || match(ContentType.Application.OctetStream))

private val entityTag = Regex(""""[^"]*"""")

/**
 * Decides how to compress an answer of this [type]: as the client wants, or not at all if this is null. [size] is how
 * many bytes it has, if that is known. If it has an [etag], the client may already know it in one of the ways that it
 * accepts, and then it is that one, so that it is told that nothing has changed.
 */
internal fun ApplicationCall.negotiateCoding(type: ContentType, size: Long? = null, etag: String? = null): Coding? {
    if (!type.isCompressible || size != null && size < WORTH_IT) return null
    response.header(HttpHeaders.Vary, HttpHeaders.AcceptEncoding) // RFC 9110 section 12.5.5
    val accepted = acceptedCodings(request.headers.getAll(HttpHeaders.AcceptEncoding)?.joinToString(","))
    val known = listOf(HttpHeaders.IfMatch, HttpHeaders.IfNoneMatch).flatMap { request.headers.getAll(it).orEmpty() }
        .flatMap { header -> entityTag.findAll(header).map { it.value } }
    return accepted.filter { etag?.withCoding(it) in known }.ifEmpty { accepted }.first()
}
