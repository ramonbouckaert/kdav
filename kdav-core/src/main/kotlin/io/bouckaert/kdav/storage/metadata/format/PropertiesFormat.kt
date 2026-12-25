package io.bouckaert.kdav.storage.metadata.format

import io.bouckaert.kdav.xml.XmlWriter
import io.bouckaert.kdav.xml.childElements
import io.bouckaert.kdav.xml.parseDocument
import org.w3c.dom.Element

/** An XML document with whole property elements in a `DAV:prop`, as in a PROPPATCH. */
internal object PropertiesFormat : Format<List<Element>> {
    override fun write(value: List<Element>): ByteArray =
        buildString { XmlWriter(this).document("prop") { value.forEach { copy(it) } } }.toByteArray()

    override fun read(content: ByteArray): List<Element> = parseDocument(content).childElements
}
