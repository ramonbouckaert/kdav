package io.bouckaert.kdav.protocol.method.namespace

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.binding.BindingRequest
import io.bouckaert.kdav.protocol.binding.LockConditions
import io.bouckaert.kdav.protocol.binding.checkOverwrite
import io.bouckaert.kdav.protocol.binding.isFixed
import io.bouckaert.kdav.protocol.binding.newMember
import io.bouckaert.kdav.protocol.binding.requireCollection
import io.bouckaert.kdav.protocol.binding.respondBinding
import io.bouckaert.kdav.protocol.binding.source
import io.bouckaert.kdav.protocol.binding.withBindingConditions
import io.bouckaert.kdav.protocol.condition.lockTokens
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.forbidden
import io.bouckaert.kdav.protocol.http.REBIND
import io.bouckaert.kdav.protocol.http.overwrite
import io.bouckaert.kdav.protocol.http.receiveXml
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.protocol.ordering.position
import io.bouckaert.kdav.storage.MemberException

/** Moves a resource into a collection, all at once or not at all (RFC 5842 section 6). */
internal object RebindMethod : DavMethod {
    override val name = REBIND

    override suspend fun Exchange.answer() {
        rights.require(target, Privilege.Bind)
        val request = BindingRequest(call.receiveXml(), "rebind")
        requireCollection("rebind-into-collection")
        val source = source(request, "rebind-source-exists")
        if (source.path.isFixed) forbidden()
        if (target.path.isWithin(source.path)) forbidden("cycle-allowed")
        val new = newMember(request)
        val locks = LockConditions(
            target.path to "locked-update-allowed",
            new.path to "protected-url-modification-allowed",
            source.path.parent to "locked-source-collection-update-allowed",
            source.path to "protected-source-url-deletion-allowed",
        )
        rights.require(source.parent, Privilege.Unbind)
        val overwrite = call.overwrite
        val collection = store.find(target.path)
        val position = position(target)
        val result = withBindingConditions(urls, "rebind-source-exists", locks) {
            val result = store.move(source.path, new.path, call.lockTokens, position) { _, replaced ->
                checkOverwrite(replaced, overwrite)
                if (replaced != null) rights.require(target, collection, Privilege.Unbind)
            }
            result.also { result.failures.firstOrNull()?.let { throw MemberException(it) } }
        }
        respondBinding(new, result.created, result.resource?.isCollection == true)
    }
}
