package io.bouckaert.kdav.protocol.condition

import io.bouckaert.kdav.compression.Coding
import io.bouckaert.kdav.protocol.compression.ENTITY_TAG
import io.bouckaert.kdav.protocol.compression.withAnyCoding
import io.bouckaert.kdav.protocol.compression.withCoding
import io.bouckaert.kdav.protocol.failure.ConditionFailedException
import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.protocol.http.parseHttpDate
import io.bouckaert.kdav.protocol.property.file.KDAV_UNMODIFIED_SINCE
import io.bouckaert.kdav.protocol.property.file.parseExactTime
import io.bouckaert.kdav.storage.Resource
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import java.time.Instant

/** Evaluates the `If` header, then HTTP's conditional headers in the order given by RFC 9110 section 13.2.2. */
internal fun ApplicationCall.checkPreconditions(resource: Resource?) {
    if (ifHeader?.matches(resource) == false) throw ConditionFailedException()
    checkPreconditions(resource?.let { ResourceState(it.etag?.withAnyCoding.orEmpty(), it.modified) }, isRead = false)
}

/**
 * Like [checkPreconditions], but for sending the content of the [resource], compressed with this [coding] if that is
 * not null. Reading a collection gives a listing, which changes more often than the collection. So it has no time, and
 * conditions on that are ignored (RFC 9110 sections 13.1.3 and 13.1.4).
 */
internal fun ApplicationCall.checkPreconditionsOfRead(resource: Resource, coding: Coding? = null) {
    if (ifHeader?.matches(resource) == false) throw ConditionFailedException()
    val modified = if (resource.isCollection) null else resource.modified
    checkPreconditions(ResourceState(setOfNotNull(resource.etag?.withCoding(coding)), modified), isRead = true)
}

/** Evaluates HTTP's conditional headers for reading something that is not in the store, and has only an [etag]. */
internal fun ApplicationCall.checkPreconditions(etag: String) =
    checkPreconditions(ResourceState(setOf(etag), modified = null), isRead = true)

private fun ApplicationCall.checkPreconditions(state: ResourceState?, isRead: Boolean) {
    val headers = ConditionalHeaders(request.headers)
    if (!headers.isExpectedVersion(state)) throw ConditionFailedException()
    if (!headers.isNewVersion(state, isRead)) {
        throw if (isRead) DavException(HttpStatusCode.NotModified) else ConditionFailedException()
    }
}

/** HTTP's own conditions for a request (RFC 9110 section 13.1). The state of a resource is null if there is none. */
private class ConditionalHeaders(private val headers: Headers) {
    /** If-Match, or failing that [KDAV_UNMODIFIED_SINCE], or failing that If-Unmodified-Since. */
    fun isExpectedVersion(state: ResourceState?): Boolean {
        val ifMatch = joined(HttpHeaders.IfMatch)
        if (ifMatch != null) return matches(ifMatch, state, strong = true)
        val modified = state?.modified ?: return true
        val exactly = headers[KDAV_UNMODIFIED_SINCE]?.let(::parseExactTime)
        if (exactly != null) return modified <= exactly.time
        val since = date(HttpHeaders.IfUnmodifiedSince)
        return since == null || modified.epochSecond <= since
    }

    /** If-None-Match, or failing that If-Modified-Since, which applies only to reads. */
    fun isNewVersion(state: ResourceState?, isRead: Boolean): Boolean {
        val ifNoneMatch = joined(HttpHeaders.IfNoneMatch)
        if (ifNoneMatch != null) return !matches(ifNoneMatch, state, strong = false)
        val since = if (isRead) date(HttpHeaders.IfModifiedSince) else null
        return since == null || state?.modified == null || state.modified.epochSecond > since
    }

    private fun matches(header: String, state: ResourceState?, strong: Boolean): Boolean = when {
        state == null -> false
        header.trim() == "*" -> true
        else -> entityTag.findAll(header).any { tag ->
            tag.groupValues[2] in state.etags && !(strong && tag.groupValues[1].isNotEmpty())
        }
    }

    private fun joined(name: String): String? = headers.getAll(name)?.joinToString(",")

    /** Seconds since the epoch. Invalid dates are ignored, as HTTP requires, and so are several. */
    private fun date(name: String): Long? = headers.getAll(name)?.singleOrNull()?.let(::parseHttpDate)?.epochSecond

    private companion object {
        val entityTag = Regex("""(W/)?($ENTITY_TAG)""")
    }
}

/**
 * What conditions are about. The [etags] are what clients can know the content by. When it is sent, that is only one,
 * but whoever wants to change it may have got it compressed or not. There is not always a time when it was [modified].
 */
private class ResourceState(val etags: Set<String>, val modified: Instant?)
