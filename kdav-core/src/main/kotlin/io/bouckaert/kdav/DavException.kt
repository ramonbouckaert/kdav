package io.bouckaert.kdav

import io.ktor.http.HttpStatusCode

/**
 * Ends the request with [status], and with a `DAV:error` body if there is a [condition] to report. If the
 * condition is about another URL, that is [href].
 */
internal open class DavException(
    val status: HttpStatusCode,
    val condition: String? = null,
    val href: String? = null,
) : Exception(condition ?: status.toString())

/** A conditional header in the request is false. Other things can cause a 412 too. */
internal class ConditionFailedException(condition: String? = null) :
    DavException(HttpStatusCode.PreconditionFailed, condition)
