package io.bouckaert.kdav

import io.bouckaert.kdav.storage.LockedException
import io.bouckaert.kdav.storage.Redirect
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.ktor.http.HttpStatusCode
import org.w3c.dom.Element

internal const val REDIRECT_REF = "Redirect-Ref"
internal const val APPLY_TO_REDIRECT_REF = "Apply-To-Redirect-Ref"

internal val REF_TARGET = dav("reftarget")
internal val REDIRECT_LIFETIME = dav("redirect-lifetime")
private val PERMANENT = dav("permanent")
private val TEMPORARY = dav("temporary")

/** The body of a MKREDIRECTREF or UPDATEREDIRECTREF (RFC 4437), whose root is the `DAV:` element [method]. */
internal class RedirectRequest(body: ByteArray, method: String) {
    private val root = parseXml(body)

    init {
        if (root.qName != dav(method)) throw DavException(HttpStatusCode.BadRequest)
    }

    /** Null if the request does not say. */
    val target: String? = root.child(REF_TARGET)?.let { target(it) }

    /** Null if the request does not say. */
    val isPermanent: Boolean? = root.child(REDIRECT_LIFETIME)?.let { isPermanent(it) }

    private fun target(element: Element): String {
        val href = element.childElements.singleOrNull { it.qName == dav("href") }
            ?: throw DavException(HttpStatusCode.BadRequest)
        return UriReference.parse(href.textContent.trim())?.toString()
            ?: throw DavException(HttpStatusCode.Forbidden, "legal-reftarget")
    }

    private fun isPermanent(element: Element): Boolean {
        val lifetimes = element.childElements.map { it.qName }
        val known = lifetimes.filter { it == PERMANENT || it == TEMPORARY }
        if (lifetimes.isEmpty() || known.size > 1) throw DavException(HttpStatusCode.BadRequest)
        if (known.isEmpty()) throw DavException(HttpStatusCode.Forbidden, "redirect-lifetime-supported")
        return known.single() == PERMANENT
    }
}

/** RFC 4437 section 13.1. */
internal val Redirect.status: HttpStatusCode
    get() = if (isPermanent) HttpStatusCode.MovedPermanently else HttpStatusCode.Found

/** The content of `DAV:redirect-lifetime`. */
internal fun XmlWriter.lifetime(redirect: Redirect) = element(if (redirect.isPermanent) PERMANENT else TEMPORARY)

/**
 * Where a request goes that started with [reference], the absolute URL of this redirect, and went on with
 * [remainder] (RFC 4437 section 11).
 */
internal fun Redirect.location(reference: String, remainder: String = ""): String {
    val base = checkNotNull(UriReference.parse(reference)) { "$reference is not a URL" }
    val location = checkNotNull(UriReference.parse(target)).resolve(base)
    return (if (remainder.startsWith('/')) location.removeSuffix("/") else location) + remainder
}

/** Runs [change], reporting failures with the preconditions that RFC 4437 sections 6 and 7 define. */
internal inline fun <T> withRedirectConditions(target: Target, change: () -> T): T = try {
    change()
} catch (e: StoreException) {
    throw when (e.reason) {
        Reason.NotFound -> DavException(HttpStatusCode.NotFound, "must-be-redirectref")
        Reason.AlreadyExists -> DavException(HttpStatusCode.Conflict, "resource-must-be-null")
        Reason.ParentNotFound -> DavException(HttpStatusCode.Conflict, "parent-resource-must-be-non-null")
        Reason.NameNotAllowed, Reason.NameTooLong -> DavException(HttpStatusCode.Forbidden, "name-allowed")
        else if e is LockedException ->
            DavException(HttpStatusCode.Locked, e.condition, e.href(target), "locked-update-allowed")
        else -> e
    }
}
