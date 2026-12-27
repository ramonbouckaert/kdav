package io.bouckaert.kdav.fuse.client

import java.io.IOException

/** The server has refused a request, with this HTTP [status]. */
internal class StatusException(val status: Int, request: String) : IOException("$request: $status")

/** Every other status is a failure, also one that is not known (RFC 9110 section 15). */
internal val SUCCESS = 200..299
