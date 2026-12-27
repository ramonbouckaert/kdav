package io.bouckaert.kdav.protocol.method.namespace

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.access.privilege.find
import io.bouckaert.kdav.protocol.condition.lockTokens
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.http.MOVE
import io.bouckaert.kdav.protocol.http.isInfinite
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.protocol.ordering.position

/** Moves a resource, with everything in it. */
internal object MoveMethod : DavMethod {
    override val name = MOVE
    override val takesBody = false

    override suspend fun Exchange.answer() {
        rights.require(target.parent, Privilege.Unbind)
        val resource = find()
        if (resource.isCollection && call.isInfinite != true) badRequest()
        transfer(resource) { destination, check ->
            val collection = destination.parent
            val parent = store.find(collection.path, urls)
            rights.require(collection, parent, Privilege.Bind)
            val position = position(collection)
            store.move(target.path, destination.path, call.lockTokens, position) { source, replaced ->
                if (replaced != null) rights.require(collection, parent, Privilege.Unbind)
                check(source, replaced)
            }
        }
    }
}
