package io.bouckaert.kdav.protocol.property

import io.bouckaert.kdav.protocol.property.value.PropertyValue
import io.bouckaert.kdav.xml.Write
import javax.xml.namespace.QName

/** All of the [properties] that the server works out for [R], in the order that they are reported in. */
internal class LiveProperties<in R : Described>(properties: List<LiveProperty<R>>) {
    private val byName = properties.associateBy { it.name }

    val names: Set<QName> get() = byName.keys
    val namesNotInAll: Set<QName> = byName.filterValues { !it.isInAll }.keys

    /** The ones that clients cannot change. */
    val protectedNames: Set<QName> = byName.filterValues { it.isProtected }.keys

    /** The ones whose values have a known type, with that type. */
    val datatypes: Map<QName, String> = properties.mapNotNull { it.datatype?.let { type -> it.name to type } }.toMap()

    init {
        require(byName.size == properties.size) { "Two properties have the same name" }
    }

    /** Writes the whole element of the property called [name]. Null if it is not defined on the [resource]. */
    fun property(name: QName, resource: R): Write? =
        byName[name]?.content(resource)?.let { content -> { element(name) { content() } } }

    /** What a search can know about the property called [name]. Null if it is not defined on the [resource]. */
    fun value(name: QName, resource: R): PropertyValue? = byName[name]?.value(resource)

    /** The names of the ones that are defined on the [resource]. */
    fun definedOn(resource: R): Set<QName> = byName.filterValues { it.content(resource) != null }.keys
}
