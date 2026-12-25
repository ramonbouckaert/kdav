package io.bouckaert.kdav.protocol.method.write

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.access.acl.AclRequest
import io.bouckaert.kdav.protocol.condition.checkPreconditions
import io.bouckaert.kdav.protocol.condition.lockTokens
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.protocol.http.ACL
import io.bouckaert.kdav.protocol.http.receiveXml
import io.bouckaert.kdav.protocol.method.DavMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond

/** Changes who may do what with a resource (RFC 3744 section 8.1). */
internal object AclMethod : DavMethod {
    override val name = ACL

    override suspend fun Exchange.answer() {
        rights.require(target, Privilege.WriteAcl)
        val resource = find()
        val request = AclRequest(call.receiveXml(), urls)
        call.checkPreconditions(resource)
        store.updatePermissions(target.path, call.lockTokens) { current ->
            call.checkPreconditions(current)
            // Only missing if the application does not allow native calls.
            val permissions = current.permissions ?: throw DavException(HttpStatusCode.NotImplemented)
            request.permissions(permissions, principals)
        }
        call.respond(HttpStatusCode.OK)
    }
}
