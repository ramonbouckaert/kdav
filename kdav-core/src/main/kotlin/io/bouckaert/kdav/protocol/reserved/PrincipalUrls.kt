package io.bouckaert.kdav.protocol.reserved

import io.bouckaert.kdav.protocol.access.principal.Principals
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.http.PROPFIND
import io.bouckaert.kdav.protocol.http.REPORT
import io.bouckaert.kdav.protocol.method.ComplianceClasses
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.protocol.method.SupportedMethods
import io.bouckaert.kdav.protocol.method.answerWith
import io.bouckaert.kdav.protocol.method.respondOptions
import io.bouckaert.kdav.storage.ResourcePath

/**
 * Principals. RFC 3744 section 2 asks only for PROPFIND, so the `DAV` header leaves out the classes that would promise
 * more methods (RFC 4918 section 18).
 */
internal object PrincipalUrls : ReservedUrls {
    override val root: ResourcePath get() = Principals.ROOT

    override suspend fun Exchange.answer(method: DavMethod) {
        findReadable()
        when (method.name) {
            PROPFIND, REPORT -> answerWith(method)
            else -> respondOptions(SupportedMethods.principal) {
                val canHaveVersions = store.find(ResourcePath(emptyList()))?.canHaveVersions == true
                ComplianceClasses.outsideStore(canHaveVersions)
            }
        }
    }
}
