package io.bouckaert.kdav.protocol.property.update.rule

import io.bouckaert.kdav.protocol.property.UNSUPPORTED_PROPERTY
import io.bouckaert.kdav.protocol.property.unsupportedProperties
import io.bouckaert.kdav.protocol.property.update.PropertyChange
import io.bouckaert.kdav.protocol.property.update.PropertyRule
import io.bouckaert.kdav.protocol.property.update.Refusal
import io.bouckaert.kdav.storage.Resource
import io.ktor.http.HttpStatusCode

/** Storing one of these would pretend that it means something here (RFC 3253 section 3.12). */
internal object UnsupportedPropertyRule : PropertyRule {
    override fun refusal(change: PropertyChange, resource: Resource?): Refusal? =
        if (change.name in unsupportedProperties) Refusal(HttpStatusCode.Forbidden, UNSUPPORTED_PROPERTY) else null
}
