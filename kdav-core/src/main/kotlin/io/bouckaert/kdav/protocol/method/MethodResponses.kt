package io.bouckaert.kdav.protocol.method

import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.storage.Resource
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.httpMethod
import io.ktor.server.response.header
import io.ktor.server.response.respond

/** Says that these [methods] work here. */
internal fun Exchange.allow(methods: List<HttpMethod>) =
    call.response.header(HttpHeaders.Allow, methods.joinToString { it.value })

/** Refuses the request because its method does not work on [resource]. */
internal fun Exchange.methodNotAllowed(resource: Resource): Nothing {
    allow(SupportedMethods.of(resource))
    throw DavException(HttpStatusCode.MethodNotAllowed)
}

/** Fails unless the request's method works on [resource]. */
internal fun Exchange.requireSupported(resource: Resource) {
    if (call.request.httpMethod !in SupportedMethods.of(resource)) methodNotAllowed(resource)
}

/**
 * Answers OPTIONS for something that is not a resource in the store, on which only these [methods] work and which has
 * these [classes] of compliance. Any other method is refused.
 */
internal suspend inline fun Exchange.respondOptions(methods: List<HttpMethod>, classes: () -> String) {
    val isOptions = call.request.httpMethod == HttpMethod.Options
    allow(methods)
    if (isOptions) call.response.header(HttpHeaders.DAV, classes())
    call.respond(if (isOptions) HttpStatusCode.OK else HttpStatusCode.MethodNotAllowed)
}
