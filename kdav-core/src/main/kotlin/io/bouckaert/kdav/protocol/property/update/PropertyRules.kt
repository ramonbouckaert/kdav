package io.bouckaert.kdav.protocol.property.update

import io.bouckaert.kdav.protocol.property.RESOURCE_TYPE
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.xml.childElements
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.qName
import io.ktor.http.HttpStatusCode
import javax.xml.namespace.QName

/** Everything that limits changes to properties. The first of the [rules] that does not allow one counts. */
internal class PropertyRules(private val rules: List<PropertyRule>) {
    /** The ones of [changes] that cannot be made to [resource]. */
    fun refusals(changes: List<PropertyChange>, resource: Resource): Map<QName, Refusal> =
        changes.refusals { refusal(it, resource) }

    /** The ones of [changes] that cannot be made to a new collection. */
    fun refusalsInMkcol(changes: List<PropertyChange>): Map<QName, Refusal> =
        changes.refusals { if (it.name == RESOURCE_TYPE) typeRefusal(it) else refusal(it, resource = null) }

    private fun refusal(change: PropertyChange, resource: Resource?) =
        rules.firstNotNullOfOrNull { it.refusal(change, resource) }

    /** The type of a new collection can be set, but only to that of a plain collection. */
    private fun typeRefusal(change: PropertyChange): Refusal? {
        val types = change.value?.childElements.orEmpty().map { it.qName }.toSet()
        return if (types == setOf(dav("collection"))) null else Refusal(HttpStatusCode.Forbidden, "valid-resourcetype")
    }

    private inline fun List<PropertyChange>.refusals(refusal: (PropertyChange) -> Refusal?) =
        mapNotNull { change -> refusal(change)?.let { change.name to it } }.toMap()
}
