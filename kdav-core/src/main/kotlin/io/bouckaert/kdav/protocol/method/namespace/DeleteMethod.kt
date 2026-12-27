package io.bouckaert.kdav.protocol.method.namespace

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.condition.checkPreconditions
import io.bouckaert.kdav.protocol.condition.lockTokens
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.exchange.respondFailures
import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.http.isInfinite
import io.bouckaert.kdav.protocol.method.DavMethod
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond

/** Deletes a resource, with everything in it. */
internal object DeleteMethod : DavMethod {
    override val name = HttpMethod.Delete
    override val takesBody = false

    override suspend fun Exchange.answer() {
        rights.require(target.parent, Privilege.Unbind)
        if (find().isCollection && call.isInfinite != true) badRequest()
        val failures = store.delete(target.path, call.lockTokens) { call.checkPreconditions(it) }
        if (failures.isEmpty()) call.respond(HttpStatusCode.NoContent) else respondFailures(target, failures)
    }
}
