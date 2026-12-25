package io.bouckaert.kdav.protocol.condition

import io.bouckaert.kdav.protocol.http.parseHttpDate
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders

/** HTTP's own conditions for a request (RFC 9110 section 13.1). The state of a resource is null if there is none. */
internal class ConditionalHeaders(private val headers: Headers) {
    /** If-Match, or failing that If-Unmodified-Since. */
    fun isExpectedVersion(state: ResourceState?): Boolean {
        val ifMatch = joined(HttpHeaders.IfMatch)
        if (ifMatch != null) return matches(ifMatch, state, strong = true)
        val since = date(HttpHeaders.IfUnmodifiedSince)
        return since == null || state?.modified == null || state.modified <= since
    }

    /** If-None-Match, or failing that If-Modified-Since, which applies only to reads. */
    fun isNewVersion(state: ResourceState?, isRead: Boolean): Boolean {
        val ifNoneMatch = joined(HttpHeaders.IfNoneMatch)
        if (ifNoneMatch != null) return !matches(ifNoneMatch, state, strong = false)
        val since = if (isRead) date(HttpHeaders.IfModifiedSince) else null
        return since == null || state?.modified == null || state.modified > since
    }

    private fun matches(header: String, state: ResourceState?, strong: Boolean): Boolean = when {
        state == null -> false
        header.trim() == "*" -> true
        else -> entityTag.findAll(header).any { tag ->
            tag.groupValues[2] == state.etag && !(strong && tag.groupValues[1].isNotEmpty())
        }
    }

    private fun joined(name: String): String? = headers.getAll(name)?.joinToString(",")

    /** Seconds since the epoch. Invalid dates are ignored, as HTTP requires. */
    private fun date(name: String): Long? = headers[name]?.let(::parseHttpDate)?.epochSecond

    private companion object {
        val entityTag = Regex("""(W/)?("[^"]*")""")
    }
}
