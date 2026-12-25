package io.bouckaert.kdav.protocol.method.version

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.condition.checkPreconditions
import io.bouckaert.kdav.protocol.condition.lockTokens
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.http.VERSION_CONTROL
import io.bouckaert.kdav.protocol.http.optionalElement
import io.bouckaert.kdav.protocol.http.receiveXml
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.protocol.method.requireSupported
import io.bouckaert.kdav.protocol.version.withVersionKept
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.header
import io.ktor.server.response.respond

/** Makes the first version of a file, unless it has one already (RFC 3253 section 3.5). */
internal object VersionControlMethod : DavMethod {
    override val name = VERSION_CONTROL

    override suspend fun Exchange.answer() {
        rights.require(target, Privilege.WriteProperties)
        optionalElement(call.receiveXml(), "version-control")
        requireSupported(find())
        withVersionKept("put-under-version-control") {
            store.addVersion(target.path, call.lockTokens) {
                call.checkPreconditions(it)
                it.versions == null
            }
        }
        call.response.header(HttpHeaders.CacheControl, "no-cache")
        call.respond(HttpStatusCode.OK)
    }
}
