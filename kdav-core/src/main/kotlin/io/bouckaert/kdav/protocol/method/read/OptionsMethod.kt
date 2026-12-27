package io.bouckaert.kdav.protocol.method.read

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.content.acceptPatch
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.method.ComplianceClasses
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.protocol.method.SupportedMethods
import io.bouckaert.kdav.protocol.method.allow
import io.bouckaert.kdav.protocol.search.GRAMMARS
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.header
import io.ktor.server.response.respond

/** Says what can be done with a resource. */
internal object OptionsMethod : DavMethod {
    override val name = HttpMethod.Options

    override suspend fun Exchange.answer() {
        rights.require(target, Privilege.Read)
        val resource = store.find(target.path)
        call.response.header(HttpHeaders.DAV, ComplianceClasses.of(resource))
        if (resource != null) call.response.header("DASL", GRAMMARS)
        call.response.header("MS-Author-Via", "DAV") // tells Microsoft's clients to use WebDAV (MS-WDVSE section 2.2.2)
        val methods = SupportedMethods.of(resource)
        allow(methods)
        if (HttpMethod.Patch in methods) call.acceptPatch()
        call.respond(HttpStatusCode.OK)
    }
}
