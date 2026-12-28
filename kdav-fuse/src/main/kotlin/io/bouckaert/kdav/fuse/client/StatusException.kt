package io.bouckaert.kdav.fuse.client

import java.io.IOException

/** The server has refused a request, with this HTTP [status]. */
internal class StatusException(val status: Int, request: String) : IOException("$request: $status")
