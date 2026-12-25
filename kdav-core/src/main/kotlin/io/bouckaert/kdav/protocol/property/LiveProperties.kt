package io.bouckaert.kdav.protocol.property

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

    operator fun get(name: QName): LiveProperty<R>? = byName[name]

    /** The names of the ones that are defined on the [resource]. */
    fun definedOn(resource: R): Set<QName> = byName.filterValues { it.content(resource) != null }.keys
}
