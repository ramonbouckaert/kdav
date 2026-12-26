package io.bouckaert.kdav.protocol.method.write

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.condition.checkPreconditions
import io.bouckaert.kdav.protocol.condition.lockTokens
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.http.ORDERPATCH
import io.bouckaert.kdav.protocol.http.receiveXml
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.protocol.method.requireSupported
import io.bouckaert.kdav.protocol.ordering.OrderRequest
import io.bouckaert.kdav.protocol.response.failure
import io.bouckaert.kdav.protocol.response.respondMultiStatus
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond

/** Changes the order of a collection's members (RFC 3648 section 7). */
internal object OrderpatchMethod : DavMethod {
    override val name = ORDERPATCH

    override suspend fun Exchange.answer() {
        rights.require(target, Privilege.WriteProperties)
        val request = OrderRequest(call.receiveXml())
        val collection = find()
        requireSupported(collection)
        call.checkPreconditions(collection)
        val failures = store.reorder(target.path, request.placements, call.lockTokens) { current ->
            call.checkPreconditions(current)
            request.orderingType(current.orderingType)
        }
        if (failures.isEmpty()) return call.respond(HttpStatusCode.OK)
        call.respondMultiStatus { for (failure in failures) write { failure(urls, failure) } }
    }
}
