package io.bouckaert.kdav.protocol.failure

import io.ktor.http.HttpStatusCode

/** For a request that makes no sense, whatever it is for. */
internal fun badRequest(): Nothing = throw DavException(HttpStatusCode.BadRequest)

internal fun forbidden(condition: String? = null): Nothing = throw DavException(HttpStatusCode.Forbidden, condition)

internal fun conflict(condition: String? = null): Nothing = throw DavException(HttpStatusCode.Conflict, condition)

internal fun notFound(condition: String? = null): Nothing = throw DavException(HttpStatusCode.NotFound, condition)

/** For a request that kdav understands, but that has something in it which it does not support. */
internal fun unprocessable(): Nothing = throw DavException(HttpStatusCode.UnprocessableEntity)
