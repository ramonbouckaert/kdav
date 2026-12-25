package io.bouckaert.kdav.protocol.property.update.rule

import io.bouckaert.kdav.protocol.property.LiveProperties
import io.bouckaert.kdav.protocol.property.update.PropertyChange
import io.bouckaert.kdav.protocol.property.update.PropertyRule
import io.bouckaert.kdav.protocol.property.update.Refusal
import io.bouckaert.kdav.storage.Resource
import io.ktor.http.HttpStatusCode

/** Keeps clients from changing what the server works out. */
internal class ProtectedPropertyRule(private val live: LiveProperties<*>) : PropertyRule {
    override fun refusal(change: PropertyChange, resource: Resource?): Refusal? =
        if (change.name !in live.protectedNames) null
        else Refusal(HttpStatusCode.Forbidden, "cannot-modify-protected-property")
}
