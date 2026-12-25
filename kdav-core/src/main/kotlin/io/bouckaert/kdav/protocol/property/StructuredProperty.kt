package io.bouckaert.kdav.protocol.property

import io.bouckaert.kdav.protocol.property.value.PropertyValue
import io.bouckaert.kdav.xml.Write
import javax.xml.namespace.QName

/** A property that can have elements in it. A search can only find out whether it is defined. */
internal class StructuredProperty<in R : Described>(
    override val name: QName,
    override val isInAll: Boolean = false,
    private val contentOf: (R) -> Write?,
) : LiveProperty<R> {
    override fun content(resource: R): Write? = contentOf(resource)

    override fun value(resource: R): PropertyValue? = content(resource)?.let { PropertyValue(text = null) }
}
