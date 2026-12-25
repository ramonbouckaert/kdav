package io.bouckaert.kdav.protocol.property

import io.bouckaert.kdav.protocol.property.value.PropertyValue
import io.bouckaert.kdav.xml.Write
import javax.xml.namespace.QName

/** A property whose value the server works out, where it is defined. [R] is what can have it. */
internal interface LiveProperty<in R : Described> {
    val name: QName

    /**
     * Whether `allprop` has it. RFC 4331 section 2, RFC 5995 section 3.2.1, RFC 5842 section 3, RFC 4437 section 13,
     * RFC 3648 section 4.1, RFC 3253 section 3.11, RFC 3744 section 5 and RFC 6578 section 4 ask for theirs to be left
     * out. RFC 5397 and RFC 5323 do not say, but their properties tell a client nothing that depends on the resource.
     * RFC 4918 section 9.1 lets a server leave out any live property that it does not define itself.
     */
    val isInAll: Boolean

    /** Whether clients cannot change it. */
    val isProtected: Boolean get() = true

    /** The type that XML Schema has for the value, if that is known. */
    val datatype: String? get() = null

    /** Writes the value for a [resource]. Null if the property is not defined on it. */
    fun content(resource: R): Write?

    /** What a search can know about the value. Null if the property is not defined on the [resource]. */
    fun value(resource: R): PropertyValue?
}
