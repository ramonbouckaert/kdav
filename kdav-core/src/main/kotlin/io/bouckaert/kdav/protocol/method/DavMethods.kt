package io.bouckaert.kdav.protocol.method

import io.ktor.http.HttpMethod

/** Every method that kdav has. */
internal class DavMethods(methods: List<DavMethod>) {
    private val byName = methods.associateBy { it.name }

    init {
        require(byName.size == methods.size) { "Two methods have the same name" }
        // Otherwise clients would be told about a method that does not work, or not about one that does.
        require(byName.keys == SupportedMethods.all) { "The methods are not the same as the supported ones" }
    }

    operator fun get(name: HttpMethod): DavMethod? = byName[name]
}
