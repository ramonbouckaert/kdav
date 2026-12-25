package io.bouckaert.kdav.storage.metadata

import io.bouckaert.kdav.xml.CONTENT_LANGUAGE
import io.bouckaert.kdav.xml.davElement
import io.bouckaert.kdav.xml.qName
import org.w3c.dom.Element
import org.xml.sax.SAXException
import javax.xml.namespace.QName

/** What was recorded about a resource when it was read. The [attributes] are as they were written, by their names. */
internal class Metadata(val attributes: Map<String, ByteArray>) {
    /** Null if there is nothing that kdav understands. A damaged field must not make a resource unusable. */
    operator fun <T : Any> get(field: Field<T>): T? = runCatching { intact(field) }.getOrNull()

    /** Like [get], but fails if the [field] is damaged. This is for changes, which would lose what is there. */
    fun <T : Any> intact(field: Field<T>): T? = try {
        attributes[field.name]?.let { field.read(it) }
    } catch (e: SAXException) {
        throw IllegalStateException("What is stored in user.${field.name} is damaged", e)
    }

    /** The properties that clients have set, wherever they are recorded. Fails if they are damaged. */
    fun properties(): Map<QName, Element> {
        val language = this[Schema.language]?.let { davElement(CONTENT_LANGUAGE, it) }
        return (intact(Schema.properties).orEmpty() + listOfNotNull(language)).associateBy { it.qName }
    }

    /** Like [properties], but there are none if they are damaged. That must not make a whole collection unlistable. */
    fun readableProperties(): Map<QName, Element> = runCatching { properties() }.getOrDefault(emptyMap())

    /** The same without the attributes whose names are not [wanted]. */
    fun filter(wanted: (String) -> Boolean): Metadata = Metadata(attributes.filterKeys(wanted))
}
