package io.bouckaert.kdav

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
) : Exception(condition ?: status.toString())

/** A conditional header in the request is false. Other things can cause a 412 too. */
internal class ConditionFailedException(condition: String? = null) :
    DavException(HttpStatusCode.PreconditionFailed, condition)

/** The [privilege] that the user needs for what is at [href]. */
internal data class MissingPrivilege(val href: String, val privilege: String)

/** The user may not do this. There is at least one privilege [missing]. */
internal class MissingPrivilegesException(val missing: List<MissingPrivilege>) :
    DavException(HttpStatusCode.Forbidden, "need-privileges")
