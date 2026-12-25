package io.bouckaert.kdav.protocol.condition

import io.bouckaert.kdav.protocol.failure.ConditionFailedException
import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.storage.Resource
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall

/** Evaluates the `If` header, then HTTP's conditional headers in the order given by RFC 9110 section 13.2.2. */
internal fun ApplicationCall.checkPreconditions(resource: Resource?, isRead: Boolean = false) {
    if (ifHeader?.matches(resource) == false) throw ConditionFailedException()
    checkPreconditions(resource?.let { ResourceState(it, isRead) }, isRead)
}

/** Evaluates HTTP's conditional headers for reading something that is not in the store, and has only an [etag]. */
internal fun ApplicationCall.checkPreconditions(etag: String) =
    checkPreconditions(ResourceState(etag, modified = null), isRead = true)

private fun ApplicationCall.checkPreconditions(state: ResourceState?, isRead: Boolean) {
    val headers = ConditionalHeaders(request.headers)
    if (!headers.isExpectedVersion(state)) throw ConditionFailedException()
    if (!headers.isNewVersion(state, isRead)) {
        throw if (isRead) DavException(HttpStatusCode.NotModified) else ConditionFailedException()
    }
}
