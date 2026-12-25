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
import io.bouckaert.kdav.protocol.url.VersionPath

/** Copies a resource, or a version of one. */
internal object CopyMethod : DavMethod {
    override val name = COPY

    override suspend fun Exchange.answer() {
        rights.require(target, Privilege.Read)
        val recurse = call.isInfinite ?: if (find().isCollection) badRequest() else true
        transfer { destination, check ->
            val parent = store.find(destination.path.parent, urls)
            val position = position(destination.parent)
            val version = VersionPath.parse(target.path)
            val from = version?.file ?: target.path
            store.copy(from, destination.path, recurse, call.lockTokens, position, version?.id) { source, replaced ->
                if (replaced != null) {
                    rights.require(destination, replaced, Privilege.WriteContent, Privilege.WriteProperties)
                }
                if (replaced == null) {
                    rights.require(destination.parent, parent, Privilege.Bind)
                } else if (replaced.isCollection != source.isCollection) {
                    rights.require(destination.parent, parent, Privilege.Bind, Privilege.Unbind)
                } else if (replaced.isCollection) {
                    // Its members are replaced one by one.
                    rights.require(destination, replaced, Privilege.Bind, Privilege.Unbind)
                }
                check(source, replaced)
            }
        }
    }
}
