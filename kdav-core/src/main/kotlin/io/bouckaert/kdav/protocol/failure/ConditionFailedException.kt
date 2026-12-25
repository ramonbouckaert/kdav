package io.bouckaert.kdav.protocol.failure

import io.ktor.http.HttpStatusCode

/** A conditional header in the request is false. Other things can cause a 412 too. */
internal class ConditionFailedException(condition: String? = null) :
    DavException(HttpStatusCode.PreconditionFailed, condition)
