package io.bouckaert.kdav.protocol.condition

import io.bouckaert.kdav.protocol.access.privilege.find
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.ConditionFailedException
import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.http.LOCK
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.httpMethod
import io.ktor.util.AttributeKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The condition for a lock token that is not for any lock on the resource. */
internal const val NOT_IN_SCOPE = "lock-token-matches-request-uri"

private val key = AttributeKey<IfHeader>("kdav.If")

/** Null before [checkIfHeader], and if there is no such header. */
internal val ApplicationCall.ifHeader: IfHeader? get() = attributes.getOrNull(key)

/** The lock tokens submitted with a request. */
internal val ApplicationCall.lockTokens: Set<String> get() = ifHeader?.lockTokens.orEmpty()

/** Fails early if the `If` header is false, and keeps it to be checked again right before any change. */
internal suspend fun Exchange.checkIfHeader() {
    val values = call.request.headers.getAll(HttpHeaders.If) ?: return
    val value = values.singleOrNull() ?: badRequest()
    val header = IfHeader.parse(value) { tag ->
        val tagged = urls.resolve(tag)
        if (tagged?.path == target.path) IfHeader.Subject.RequestUri
        else IfHeader.Subject.Other(tagged?.let { store.find(it.path, urls) })
    }
    call.attributes.put(key, header)
    val current = store.find(target.path, urls)
    if (!withContext(Dispatchers.IO) { header.matches(current) }) {
        // In a LOCK, the token is for the lock to refresh.
        val isRefresh = call.request.httpMethod == LOCK && header.lockTokens.isNotEmpty()
        throw ConditionFailedException(if (isRefresh) NOT_IN_SCOPE else null)
    }
}
