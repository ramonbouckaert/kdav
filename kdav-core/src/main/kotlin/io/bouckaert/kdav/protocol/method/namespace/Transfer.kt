package io.bouckaert.kdav.protocol.method.namespace

import io.bouckaert.kdav.protocol.condition.checkPreconditions
import io.bouckaert.kdav.protocol.content.respondRepresentation
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.exchange.respondFailures
import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.failure.conflict
import io.bouckaert.kdav.protocol.http.overwrite
import io.bouckaert.kdav.protocol.url.Target
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.TransferResult
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.header
import io.ktor.server.response.respond

/**
 * Does what COPY and MOVE have in common. [transfer] makes the change, and calls `check` right before it with what is
 * at the target and at the destination.
 */
internal suspend fun Exchange.transfer(
    transfer: suspend (destination: Target, check: (Resource, Resource?) -> Unit) -> TransferResult,
) {
    val overwrite = call.overwrite
    val reference = call.request.headers[HttpHeaders.Destination] ?: badRequest()
    val destination = urls.resolve(reference) ?: throw DavException(HttpStatusCode.BadGateway)
    val isCollection = find().isCollection
    val result = transfer(destination) { source, replaced ->
        call.checkPreconditions(source)
        if (replaced != null && !overwrite) throw DavException(HttpStatusCode.PreconditionFailed)
        // A URL that ends in a slash can only name a collection.
        if (destination.hasTrailingSlash && !source.isCollection && replaced?.isCollection != true) conflict()
    }
    if (result.failures.isNotEmpty()) return respondFailures(destination, result.failures)
    if (result.created) call.response.header(HttpHeaders.Location, urls.href(destination.path, isCollection))
    val status = if (result.created) HttpStatusCode.Created else HttpStatusCode.OK
    if (respondRepresentation(destination, status, result.resource)) return
    call.respond(if (result.created) HttpStatusCode.Created else HttpStatusCode.NoContent)
}
