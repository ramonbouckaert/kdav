package io.bouckaert.kdav.protocol.method.namespace

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.binding.BindingRequest
import io.bouckaert.kdav.protocol.binding.LockConditions
import io.bouckaert.kdav.protocol.binding.requireCollection
import io.bouckaert.kdav.protocol.binding.withBindingConditions
import io.bouckaert.kdav.protocol.condition.lockTokens
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.conflict
import io.bouckaert.kdav.protocol.http.UNBIND
import io.bouckaert.kdav.protocol.http.receiveXml
import io.bouckaert.kdav.protocol.method.DavMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond

/** Removes a resource from a collection, all at once or not at all (RFC 5842 section 5). */
internal object UnbindMethod : DavMethod {
    private const val MISSING = "unbind-source-exists"

    override val name = UNBIND

    override suspend fun Exchange.answer() {
        rights.require(target, Privilege.Unbind)
        val request = BindingRequest(call.receiveXml(), "unbind")
        requireCollection("unbind-from-collection")
        val member = request.member(target) ?: conflict(MISSING)
        val locks = LockConditions(
            target.path to "locked-update-allowed",
            member.path to "protected-url-deletion-allowed",
        )
        withBindingConditions(urls, MISSING, locks) { store.unbind(member.path, call.lockTokens) }
        call.respond(HttpStatusCode.NoContent)
    }
}
