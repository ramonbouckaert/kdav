package io.bouckaert.kdav.protocol.method.write

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.condition.checkPreconditions
import io.bouckaert.kdav.protocol.condition.lockTokens
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.forbidden
import io.bouckaert.kdav.protocol.http.UPDATEREDIRECTREF
import io.bouckaert.kdav.protocol.http.receiveXml
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.protocol.redirect.RedirectRequest
import io.bouckaert.kdav.protocol.redirect.withRedirectConditions
import io.bouckaert.kdav.storage.Redirect
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond

/** Changes where a redirect reference leads (RFC 4437 section 7). */
internal object UpdateredirectrefMethod : DavMethod {
    override val name = UPDATEREDIRECTREF

    override suspend fun Exchange.answer() {
        rights.require(target, Privilege.WriteProperties)
        val request = RedirectRequest(call.receiveXml(), "updateredirectref")
        withRedirectConditions(urls) {
            store.updateRedirect(target.path, call.lockTokens) { current ->
                val redirect = current.redirect ?: forbidden("must-be-redirectref")
                call.checkPreconditions(current)
                Redirect(request.target ?: redirect.target, request.isPermanent ?: redirect.isPermanent)
            }
        }
        call.respond(HttpStatusCode.OK)
    }
}
