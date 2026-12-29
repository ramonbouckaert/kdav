package io.bouckaert.kdav.protocol.exchange

import io.bouckaert.kdav.protocol.response.failure
import io.bouckaert.kdav.protocol.response.respondMultiStatus
import io.bouckaert.kdav.protocol.url.Target
import io.bouckaert.kdav.storage.ResourceFailure
import io.ktor.http.HttpHeaders
import io.ktor.server.response.header

/** Gives the proper URL of a collection that was addressed without its trailing slash. */
internal fun Exchange.contentLocation(isCollection: Boolean) {
    if (isCollection && !target.hasTrailingSlash) {
        call.response.header(HttpHeaders.ContentLocation, urls.href(target.path, true))
    }
}

/** Reports a failure of [target] itself as the status of the response, and anything else in a multistatus. */
internal suspend fun Exchange.respondFailures(target: Target, failures: List<ResourceFailure>) {
    failures.singleOrNull()?.takeIf { it.path == target.path }?.let { throw it.cause }
    respondFailures(failures)
}

/** Reports all [failures] in a multistatus, even if there is only one. */
internal suspend fun Exchange.respondFailures(failures: List<ResourceFailure>) = call.respondMultiStatus {
    for (failure in failures) write { failure(urls, failure) }
}
