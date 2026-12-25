package io.bouckaert.kdav.protocol.redirect

import io.bouckaert.kdav.storage.Redirect
import io.bouckaert.kdav.uri.UriReference
import io.ktor.http.HttpStatusCode

/** RFC 4437 section 13.1. */
internal val Redirect.status: HttpStatusCode
    get() = if (isPermanent) HttpStatusCode.MovedPermanently else HttpStatusCode.Found

/**
 * Where a request goes that started with [reference], the absolute URL of this redirect, and went on with
 * [remainder] (RFC 4437 section 11).
 */
internal fun Redirect.location(reference: String, remainder: String = ""): String {
    val base = checkNotNull(UriReference.parse(reference)) { "$reference is not a URL" }
    val location = checkNotNull(UriReference.parse(target)).resolve(base)
    return (if (remainder.startsWith('/')) location.removeSuffix("/") else location) + remainder
}
