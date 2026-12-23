package io.bouckaert.kdav

import io.ktor.http.HttpStatusCode

/** Ends the request with [status], and with a `DAV:error` body if there is a [condition] to report. */
internal class DavException(val status: HttpStatusCode, val condition: String? = null) :
    Exception(condition ?: status.toString())
