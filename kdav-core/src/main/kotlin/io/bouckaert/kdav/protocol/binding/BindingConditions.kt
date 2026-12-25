package io.bouckaert.kdav.protocol.binding

import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.protocol.response.condition
import io.bouckaert.kdav.protocol.response.href
import io.bouckaert.kdav.protocol.url.Urls
import io.bouckaert.kdav.storage.LockedException
import io.bouckaert.kdav.storage.MemberException
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.ktor.http.HttpStatusCode

/**
 * Runs a [change] to the bindings in a collection, reporting failures with the preconditions that RFC 5842 sections
 * 4 to 6 define.
 */
internal inline fun <T> withBindingConditions(
    urls: Urls,
    missingSource: String,
    locks: LockConditions,
    change: () -> T,
): T = try {
    change()
} catch (e: StoreException) {
    val lock = (if (e is MemberException) e.member.cause else e) as? LockedException
    throw when (e.reason) {
        Reason.NotFound -> DavException(HttpStatusCode.Conflict, missingSource)
        Reason.IsCollection -> DavException(HttpStatusCode.Forbidden, "binding-allowed")
        // As far as hard links are concerned, datasets are like different servers.
        Reason.DifferentDataset -> DavException(HttpStatusCode.Forbidden, "cross-server-binding")
        Reason.NameNotAllowed, Reason.NameTooLong, Reason.AlreadyExists ->
            DavException(HttpStatusCode.Forbidden, "name-allowed")

        else if lock != null && !lock.isConflict ->
            DavException(HttpStatusCode.Locked, e.condition, e.href(urls), locks.find(lock.path))

        else -> e
    }
}
