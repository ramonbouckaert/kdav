package io.bouckaert.kdav.protocol.method.namespace

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.access.privilege.find
import io.bouckaert.kdav.protocol.condition.lockTokens
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.http.COPY
import io.bouckaert.kdav.protocol.http.isInfinite
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.protocol.ordering.position

internal object CopyMethod : DavMethod {
    override val name = COPY
    override val takesBody = false

    override suspend fun Exchange.answer() {
        val resource = find(Privilege.ReadProperties)
        if (!resource.isCollection) rights.require(target, resource, Privilege.ReadContent)
        val recurse = call.isInfinite ?: if (resource.isCollection) badRequest() else true
        transfer(resource) { destination, check ->
            val parent = store.find(destination.path.parent, urls)
            // Whoever may not add anything hears about that, and not about what else is wrong (RFC 4918 section 8.1).
            if (parent?.isCollection != true) rights.require(destination.parent, parent, Privilege.Bind)
            val position = position(destination.parent)
            store.copy(target.path, destination.path, recurse, call.lockTokens, position) { source, replaced ->
                if (replaced == null) {
                    rights.require(destination.parent, parent, Privilege.Bind)
                } else {
                    rights.require(destination, replaced, Privilege.WriteContent, Privilege.WriteProperties)
                    if (replaced.isCollection != source.isCollection) {
                        rights.require(destination.parent, parent, Privilege.Bind, Privilege.Unbind)
                    } else if (replaced.isCollection) {
                        // Its members are replaced one by one.
                        rights.require(destination, replaced, Privilege.Bind, Privilege.Unbind)
                    }
                }
                check(source, replaced)
            }
        }
    }
}
