package io.bouckaert.kdav.protocol.method.namespace

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.condition.checkPreconditions
import io.bouckaert.kdav.protocol.condition.lockTokens
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.http.MKREDIRECTREF
import io.bouckaert.kdav.protocol.http.receiveXml
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.protocol.method.requireParent
import io.bouckaert.kdav.protocol.ordering.position
import io.bouckaert.kdav.protocol.redirect.RedirectRequest
import io.bouckaert.kdav.protocol.redirect.withRedirectConditions
import io.bouckaert.kdav.storage.Redirect
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond

/** Creates a redirect reference (RFC 4437 section 6). */
internal object MkredirectrefMethod : DavMethod {
    override val name = MKREDIRECTREF

    override suspend fun Exchange.answer() {
        rights.require(target.parent, Privilege.Bind)
        val request = RedirectRequest(call.receiveXml(), "mkredirectref")
        val redirect = Redirect(request.target ?: badRequest(), isPermanent = request.isPermanent ?: false)
        withRedirectConditions(urls) {
            if (store.find(target.path) != null) throw StoreException(Reason.AlreadyExists)
            requireParent(store.find(target.path.parent))
            call.checkPreconditions(null)
            store.createRedirect(target.path, redirect, call.lockTokens, position(target.parent))
        }
        call.respond(HttpStatusCode.Created)
    }
}
