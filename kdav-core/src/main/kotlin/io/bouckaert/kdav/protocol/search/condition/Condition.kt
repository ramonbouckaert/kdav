package io.bouckaert.kdav.protocol.search.condition

import io.bouckaert.kdav.protocol.property.Described

/** Something to find out about a resource. The answer is null if that is unknown (RFC 5323 appendix A). */
internal fun interface Condition {
    fun test(resource: Described): Boolean?
}
