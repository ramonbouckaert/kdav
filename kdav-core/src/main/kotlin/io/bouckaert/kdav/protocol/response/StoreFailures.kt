package io.bouckaert.kdav.protocol.response

import io.bouckaert.kdav.protocol.url.Urls
import io.bouckaert.kdav.storage.Lock
import io.bouckaert.kdav.storage.LockedException
import io.bouckaert.kdav.storage.MemberException
import io.bouckaert.kdav.storage.ResourceFailure
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.xml.XmlWriter
import io.bouckaert.kdav.xml.dav
import io.ktor.http.HttpStatusCode

internal val Reason.status: HttpStatusCode
    get() = when (this) {
        Reason.NotFound -> HttpStatusCode.NotFound
        Reason.ParentNotFound, Reason.NotOrdered, Reason.VersionNotKept -> HttpStatusCode.Conflict
        Reason.AlreadyExists, Reason.IsCollection -> HttpStatusCode.MethodNotAllowed
        Reason.Forbidden, Reason.NotPermitted, Reason.NamedPermissionsNotSupported, Reason.NameNotAllowed,
        Reason.PositionNotFound,
        -> HttpStatusCode.Forbidden
        Reason.NameTooLong -> HttpStatusCode.RequestURITooLong
        Reason.QuotaExceeded, Reason.DiskFull, Reason.InsufficientStorage -> HttpStatusCode.InsufficientStorage
        Reason.DifferentDataset -> HttpStatusCode.BadGateway
        Reason.Locked -> HttpStatusCode.Locked
    }

/** The precondition code for this failure, if there is one. */
internal val StoreException.condition: String?
    get() = when {
        this is LockedException -> if (isConflict) "no-conflicting-lock" else "lock-token-submitted"
        this is MemberException -> member.cause.condition
        reason == Reason.QuotaExceeded -> "quota-not-exceeded"
        reason == Reason.DiskFull -> "sufficient-disk-space"
        reason == Reason.NotOrdered -> "collection-must-be-ordered"
        reason == Reason.PositionNotFound -> "segment-must-identify-member"
        reason == Reason.NamedPermissionsNotSupported -> "allowed-principal"
        else -> null
    }

/** The URL to report with the [condition]. */
internal fun StoreException.href(urls: Urls): String? = when (this) {
    is LockedException -> urls.href(lock)
    is MemberException -> member.cause.href(urls)
    else -> null
}

/** The URL where the [lock] was taken out. */
internal fun Urls.href(lock: Lock): String = href(lock.root, lock.isRootCollection)

/** Writes a `DAV:response` for a [failure] that stopped only a part of the request. */
internal fun XmlWriter.failure(urls: Urls, failure: ResourceFailure) =
    response(urls.href(failure.path, failure.isCollection)) {
        val cause = failure.cause
        status(cause.reason.status)
        cause.condition?.let { condition ->
            element(dav("error")) {
                element(dav(condition)) { cause.href(urls)?.let { element(dav("href"), it) } }
            }
        }
    }
