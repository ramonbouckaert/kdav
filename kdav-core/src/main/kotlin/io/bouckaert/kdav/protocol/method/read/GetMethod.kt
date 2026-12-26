package io.bouckaert.kdav.protocol.method.read

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.condition.checkPreconditions
import io.bouckaert.kdav.protocol.content.sendContent
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.forbidden
import io.bouckaert.kdav.protocol.listing.sendListing
import io.bouckaert.kdav.protocol.listing.sendMountDocument
import io.bouckaert.kdav.protocol.listing.sendRows
import io.bouckaert.kdav.protocol.listing.sendUpdates
import io.bouckaert.kdav.protocol.method.DavMethod
import io.ktor.http.HttpMethod

/** GET, or HEAD, which gets the same answer without a body. */
internal class GetMethod(override val name: HttpMethod) : DavMethod {
    override suspend fun Exchange.answer() {
        val resource = find(Privilege.Read)
        if (resource.isCollection) {
            when (call.request.queryParameters["action"]) {
                "davmount" -> return sendMountDocument()
                "rows" -> return sendRows(resource)
                "watch" -> return sendUpdates()
            }
            call.checkPreconditions(resource, isRead = true)
            return sendListing(resource)
        }
        if (resource.redirect != null) forbidden() // RFC 4437 section 5
        sendContent()
    }
}
