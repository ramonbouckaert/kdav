package io.bouckaert.kdav.protocol.failure

import io.bouckaert.kdav.xml.Write
import io.bouckaert.kdav.xml.dav
import io.ktor.http.HttpStatusCode

/**
 * Ends the request with [status], and with a `DAV:error` body if there is a [condition] to report. If the
 * condition is about another URL, that is [href]. The method may have a [methodCondition] of its own for the same
 * problem, which is reported too.
 */
internal open class DavException(
    val status: HttpStatusCode,
    val condition: String? = null,
    val href: String? = null,
    val methodCondition: String? = null,
) : Exception(condition ?: status.toString()) {
    /** What there is to say about the [condition], inside its element. */
    open val details: Write get() = { if (href != null) element(dav("href"), href) }
}
