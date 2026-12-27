package io.bouckaert.kdav.protocol.method

import io.bouckaert.kdav.protocol.exchange.Exchange
import io.ktor.http.HttpMethod

/** What kdav does for one HTTP method. */
internal interface DavMethod {
    val name: HttpMethod

    /** Whether requests can have a body. */
    val takesBody: Boolean get() = true

    /** Answers a request with this method, for a resource in the store or for a URL where there could be one. */
    suspend fun Exchange.answer()
}

/** Has the [method] answer this request. */
internal suspend fun Exchange.answerWith(method: DavMethod) = with(method) { answer() }
