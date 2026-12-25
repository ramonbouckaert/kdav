package io.bouckaert.kdav.protocol.property

import io.bouckaert.kdav.protocol.property.value.PropertyValue
import io.bouckaert.kdav.xml.Write
import javax.xml.namespace.QName

/** A property that is only text, of a known [datatype]. The text is null where the property is not defined. */
internal class TextProperty<in R : Described>(
    override val name: QName,
    override val datatype: String,
    override val isInAll: Boolean = false,
    override val isProtected: Boolean = true,
    /** The value in the way that the [datatype] is written, if that is not how the property is. */
    private val typedTextOf: ((R) -> String?)? = null,
    private val textOf: (R) -> String?,
) : LiveProperty<R> {
    override fun content(resource: R): Write? = textOf(resource)?.let { { text(it) } }

    override fun value(resource: R): PropertyValue? =
        textOf(resource)?.let { PropertyValue(it, datatype, if (typedTextOf == null) it else typedTextOf(resource)) }
}
