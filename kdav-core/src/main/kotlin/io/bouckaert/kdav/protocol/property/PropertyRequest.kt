package io.bouckaert.kdav.protocol.property

import javax.xml.namespace.QName

/** Which properties a client asks for. */
internal sealed interface PropertyRequest {
    /** Properties asked for by name, which are reported as missing if they are not defined. */
    val named: Set<QName>

    data object Names : PropertyRequest {
        override val named: Set<QName> get() = emptySet()
    }

    data class All(override val named: Set<QName>) : PropertyRequest

    data class Only(override val named: Set<QName>) : PropertyRequest
}
