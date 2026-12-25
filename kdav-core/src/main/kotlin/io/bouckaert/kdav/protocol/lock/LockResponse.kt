package io.bouckaert.kdav.protocol.lock

import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.exchange.contentLocation
import io.bouckaert.kdav.protocol.response.respondXml
import io.bouckaert.kdav.storage.Resource
import io.ktor.http.HttpStatusCode

/** Reports the locks that cover [resource], as LOCK must. */
internal suspend fun Exchange.respondLocks(status: HttpStatusCode, resource: Resource) {
    contentLocation(resource.isCollection)
    call.respondXml(status, "prop") { element(LOCK_DISCOVERY) { activeLocks(resource.locks, urls) } }
}
