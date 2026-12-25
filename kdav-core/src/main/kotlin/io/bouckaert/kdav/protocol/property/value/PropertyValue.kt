package io.bouckaert.kdav.protocol.property.value

import io.bouckaert.kdav.protocol.property.datatype.datatype
import io.bouckaert.kdav.xml.childElements
import org.w3c.dom.Element
import javax.xml.XMLConstants.XML_NS_URI

/** The value of a property, as far as a search can compare it. */
internal class PropertyValue(
    /** Null if the value is more than text. */
    val text: String?,
    /** The type that XML Schema has for it, if that is known. */
    val datatype: String? = null,
    /** The value in the way that its [datatype] is written, if the property itself writes it in another way. */
    private val typedText: String? = text,
    /** What `xml:lang` says about the property. */
    val language: String? = null,
) {
    /** The value of a [property] that a client has set. */
    constructor(property: Element) : this(
        text = if (property.childElements.isEmpty()) property.textContent else null,
        datatype = property.datatype?.takeIf { it in comparableDatatypes },
        language = property.getAttributeNS(XML_NS_URI, "lang").ifEmpty { null },
    )

    /** Null if this is not a value of the [type]. */
    fun scalar(type: String, isCaseless: Boolean): Scalar? =
        (if (type in textDatatypes) text else typedText)?.let { scalar(type, it, isCaseless) }

    /** What decides the place of this in a sorted result. */
    fun sortKey(isCaseless: Boolean): Scalar =
        datatype?.let { scalar(it, isCaseless) } ?: scalar("string", isCaseless) ?: Scalar.Structure
}
