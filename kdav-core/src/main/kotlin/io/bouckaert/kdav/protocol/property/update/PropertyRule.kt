package io.bouckaert.kdav.protocol.property.update

import io.bouckaert.kdav.storage.Resource

/** Limits what clients can do with some properties. */
internal fun interface PropertyRule {
    /** Null if this allows the [change] to be made to [resource], or to a new collection if that is null. */
    fun refusal(change: PropertyChange, resource: Resource?): Refusal?
}
