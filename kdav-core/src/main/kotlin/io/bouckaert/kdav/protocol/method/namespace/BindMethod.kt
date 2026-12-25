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
import io.bouckaert.kdav.protocol.http.BIND
import io.bouckaert.kdav.protocol.http.overwrite
import io.bouckaert.kdav.protocol.http.receiveXml
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.protocol.ordering.position

/** Adds a resource to a collection without removing it from where it is (RFC 5842 section 4). */
internal object BindMethod : DavMethod {
    override val name = BIND

    override suspend fun Exchange.answer() {
        rights.require(target, Privilege.Bind)
        val request = BindingRequest(call.receiveXml(), "bind")
        requireCollection("bind-into-collection")
        val source = source(request, "bind-source-exists")
        if (source.path.isFixed) forbidden("binding-allowed")
        val new = newMember(request)
        val locks = LockConditions(
            target.path to "locked-update-allowed",
            new.path to "locked-overwrite-allowed",
        )
        val overwrite = call.overwrite
        val collection = store.find(target.path)
        val position = position(target)
        // What Linux can still refuse is a link to a file that the user neither owns nor may read and write.
        rights.expect(source.withoutTrailingSlash(), Privilege.WriteContent)
        val isNew = withBindingConditions(urls, "bind-source-exists", locks) {
            store.bind(source.path, new.path, call.lockTokens, position) { _, replaced ->
                checkOverwrite(replaced, overwrite)
                if (replaced != null) rights.require(target, collection, Privilege.Unbind)
            }
        }
        respondBinding(new, isNew, isCollection = false)
    }
}
