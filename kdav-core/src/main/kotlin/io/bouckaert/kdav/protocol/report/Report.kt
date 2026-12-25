package io.bouckaert.kdav.protocol.report

import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.property.Described

/** What a client asks for with one REPORT. */
internal interface Report {
    /** Whether the request can have a depth. Most reports say that it has to be 0. */
    val canHaveDepth: Boolean get() = false

    /**
     * Answers with the report on [resource], which is the target of the request. Whatever can fail comes before the
     * response starts, so that it can still set the status.
     */
    suspend fun Exchange.answer(resource: Described, depth: Int)
}
