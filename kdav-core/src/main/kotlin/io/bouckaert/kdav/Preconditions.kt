package io.bouckaert.kdav

import io.bouckaert.kdav.storage.Resource
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.fromHttpToGmtDate
import io.ktor.server.application.ApplicationCall

private val entityTag = Regex("""(W/)?("[^"]*")""")

/** Evaluates the `If` header, then HTTP's conditional headers in the order given by RFC 9110 section 13.2.2. */
internal fun ApplicationCall.checkPreconditions(resource: Resource?, isRead: Boolean = false) {
    val headers = request.headers
    if (attributes.getOrNull(IfHeader.KEY)?.matches(resource) == false) {
        throw DavException(HttpStatusCode.PreconditionFailed)
    }
    if (!isExpectedVersion(headers, resource)) throw DavException(HttpStatusCode.PreconditionFailed)
    if (!isNewVersion(headers, resource, isRead)) {
        throw DavException(if (isRead) HttpStatusCode.NotModified else HttpStatusCode.PreconditionFailed)
    }
}

/** If-Match, or failing that If-Unmodified-Since. */
private fun isExpectedVersion(headers: Headers, resource: Resource?): Boolean {
    val ifMatch = headers.joined(HttpHeaders.IfMatch)
    if (ifMatch != null) return matches(ifMatch, resource, strong = true)
    val since = headers.date(HttpHeaders.IfUnmodifiedSince)
    return since == null || resource == null || resource.modified.epochSecond <= since
}

/** If-None-Match, or failing that If-Modified-Since, which applies only to reads. */
private fun isNewVersion(headers: Headers, resource: Resource?, isRead: Boolean): Boolean {
    val ifNoneMatch = headers.joined(HttpHeaders.IfNoneMatch)
    if (ifNoneMatch != null) return !matches(ifNoneMatch, resource, strong = false)
    val since = if (isRead) headers.date(HttpHeaders.IfModifiedSince) else null
    return since == null || resource == null || resource.modified.epochSecond > since
}

private fun matches(header: String, resource: Resource?, strong: Boolean): Boolean = when {
    resource == null -> false
    header.trim() == "*" -> true
    else -> entityTag.findAll(header).any { tag ->
        tag.groupValues[2] == resource.etag && !(strong && tag.groupValues[1].isNotEmpty())
    }
}

private fun Headers.joined(name: String): String? = getAll(name)?.joinToString(",")

/** Seconds since the epoch. Invalid dates are ignored, as HTTP requires. */
private fun Headers.date(name: String): Long? =
    get(name)?.let { runCatching { it.fromHttpToGmtDate().timestamp / 1000 }.getOrNull() }
