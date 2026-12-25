package io.bouckaert.kdav

import io.bouckaert.kdav.storage.Resource
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall

private val entityTag = Regex("""(W/)?("[^"]*")""")

/** What conditions are about. [modified] is in seconds since the epoch, and null if there is no such time. */
private class State(val etag: String?, val modified: Long?)

/**
 * Evaluates the `If` header, then HTTP's conditional headers in the order given by RFC 9110 section 13.2.2.
 *
 * Reading a collection gives a listing, which changes more often than the collection. So it has no time, and conditions
 * on that are ignored (sections 13.1.3 and 13.1.4).
 */
internal fun ApplicationCall.checkPreconditions(resource: Resource?, isRead: Boolean = false) {
    if (attributes.getOrNull(IfHeader.KEY)?.matches(resource) == false) throw ConditionFailedException()
    val state = resource?.let { State(it.etag, it.modified.epochSecond.takeUnless { _ -> isRead && it.isCollection }) }
    checkPreconditions(state, isRead)
}

/** Evaluates HTTP's conditional headers for reading something that is not in the store, and has only an [etag]. */
internal fun ApplicationCall.checkPreconditions(etag: String) = checkPreconditions(State(etag, null), isRead = true)

private fun ApplicationCall.checkPreconditions(state: State?, isRead: Boolean) {
    if (!isExpectedVersion(request.headers, state)) throw ConditionFailedException()
    if (!isNewVersion(request.headers, state, isRead)) {
        throw if (isRead) DavException(HttpStatusCode.NotModified) else ConditionFailedException()
    }
}

/** If-Match, or failing that If-Unmodified-Since. */
private fun isExpectedVersion(headers: Headers, state: State?): Boolean {
    val ifMatch = headers.joined(HttpHeaders.IfMatch)
    if (ifMatch != null) return matches(ifMatch, state, strong = true)
    val since = headers.date(HttpHeaders.IfUnmodifiedSince)
    return since == null || state?.modified == null || state.modified <= since
}

/** If-None-Match, or failing that If-Modified-Since, which applies only to reads. */
private fun isNewVersion(headers: Headers, state: State?, isRead: Boolean): Boolean {
    val ifNoneMatch = headers.joined(HttpHeaders.IfNoneMatch)
    if (ifNoneMatch != null) return !matches(ifNoneMatch, state, strong = false)
    val since = if (isRead) headers.date(HttpHeaders.IfModifiedSince) else null
    return since == null || state?.modified == null || state.modified > since
}

private fun matches(header: String, state: State?, strong: Boolean): Boolean = when {
    state == null -> false
    header.trim() == "*" -> true
    else -> entityTag.findAll(header).any { tag ->
        tag.groupValues[2] == state.etag && !(strong && tag.groupValues[1].isNotEmpty())
    }
}

private fun Headers.joined(name: String): String? = getAll(name)?.joinToString(",")

/** Seconds since the epoch. Invalid dates are ignored, as HTTP requires. */
private fun Headers.date(name: String): Long? = get(name)?.let(::parseHttpDate)?.epochSecond
