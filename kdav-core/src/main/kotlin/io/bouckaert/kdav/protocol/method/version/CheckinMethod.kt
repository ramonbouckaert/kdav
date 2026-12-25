package io.bouckaert.kdav.protocol.method.version

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.condition.checkPreconditions
import io.bouckaert.kdav.protocol.condition.lockTokens
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.conflict
import io.bouckaert.kdav.protocol.failure.forbidden
import io.bouckaert.kdav.protocol.http.CHECKIN
import io.bouckaert.kdav.protocol.http.optionalElement
import io.bouckaert.kdav.protocol.http.receiveXml
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.protocol.method.requireSupported
import io.bouckaert.kdav.protocol.url.VersionPath
import io.bouckaert.kdav.protocol.version.withVersionKept
import io.bouckaert.kdav.xml.child
import io.bouckaert.kdav.xml.dav
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.header
import io.ktor.server.response.respond

/** Makes a new version of a file that has been changed (RFC 3253 section 4.4). */
internal object CheckinMethod : DavMethod {
    override val name = CHECKIN

    override suspend fun Exchange.answer() {
        rights.require(target, Privilege.WriteProperties)
        val request = optionalElement(call.receiveXml(), "checkin")
        requireSupported(find())
        val keepsCheckedOut = request?.child(dav("keep-checked-out")) != null
        if (keepsCheckedOut) forbidden("keep-checked-out")
        val version = withVersionKept("create-version") {
            store.addVersion(target.path, call.lockTokens) {
                call.checkPreconditions(it)
                val isCheckedOut = it.versions?.isCheckedIn == false
                if (!isCheckedOut) conflict("must-be-checked-out")
                true
            }
        }
        val path = VersionPath(target.path, checkNotNull(version).id).path
        call.response.header(HttpHeaders.Location, urls.href(path, isCollection = false))
        call.response.header(HttpHeaders.CacheControl, "no-cache")
        call.respond(HttpStatusCode.Created)
    }
}
