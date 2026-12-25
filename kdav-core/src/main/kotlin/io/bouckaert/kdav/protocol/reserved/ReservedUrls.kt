package io.bouckaert.kdav.protocol.reserved

import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.storage.ResourcePath

/** Things that have URLs, but are not resources in the store. */
internal interface ReservedUrls {
    /** They are all beneath this. */
    val root: ResourcePath

    /** Answers a request for one of them, which would be up to [method] for a resource in the store. */
    suspend fun Exchange.answer(method: DavMethod)
}
