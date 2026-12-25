package io.bouckaert.kdav.protocol.redirect

import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.protocol.response.condition
import io.bouckaert.kdav.protocol.response.href
import io.bouckaert.kdav.protocol.url.Urls
import io.bouckaert.kdav.storage.LockedException
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.ktor.http.HttpStatusCode

/** Runs [change], reporting failures with the preconditions that RFC 4437 sections 6 and 7 define. */
internal inline fun <T> withRedirectConditions(urls: Urls, change: () -> T): T = try {
    change()
} catch (e: StoreException) {
    throw when (e.reason) {
        Reason.NotFound -> DavException(HttpStatusCode.NotFound, "must-be-redirectref")
        Reason.AlreadyExists -> DavException(HttpStatusCode.Conflict, "resource-must-be-null")
        Reason.ParentNotFound -> DavException(HttpStatusCode.Conflict, "parent-resource-must-be-non-null")
        Reason.NameNotAllowed, Reason.NameTooLong -> DavException(HttpStatusCode.Forbidden, "name-allowed")
        else if e is LockedException ->
            DavException(HttpStatusCode.Locked, e.condition, e.href(urls), "locked-update-allowed")
        else -> e
    }
}
