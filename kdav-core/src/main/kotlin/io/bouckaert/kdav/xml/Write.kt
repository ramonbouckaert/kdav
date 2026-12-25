package io.bouckaert.kdav.xml

import org.w3c.dom.Element

/** Writes a part of a document. */
internal typealias Write = XmlWriter.() -> Unit

/** The element that this writes. */
internal fun Write.toElement(): Element {
    val document = buildString { XmlWriter(this).document("prop") { this@toElement() } }
    return parseDocument(document.toByteArray()).childElements.single()
}
