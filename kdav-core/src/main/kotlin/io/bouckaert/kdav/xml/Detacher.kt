package io.bouckaert.kdav.xml

import org.w3c.dom.Attr
import org.w3c.dom.Element
import javax.xml.XMLConstants.XMLNS_ATTRIBUTE_NS_URI

/**
 * Copies elements of a document so that they mean the same outside it: each copy declares every namespace and
 * `xml:lang` in scope. It adds at most [room] characters to all of them together, because a small document with many
 * elements and many declarations could otherwise use up all memory.
 */
internal class Detacher(private var room: Long) {
    /** Null if there is no more room. */
    fun detach(element: Element): Element? {
        val copy = element.cloneNode(true) as Element
        generateSequence(element.parentNode as? Element) { it.parentNode as? Element }
            .flatMap { it.attributeList }
            .filter { it.namespaceURI == XMLNS_ATTRIBUTE_NS_URI || it.name == "xml:lang" }
            // The nearest ancestor wins. Looking these up by namespace would be slow if there are many.
            .filterNot { copy.hasAttribute(it.name) }
            .forEach {
                room -= it.name.length + it.value.length
                if (room < 0) return null
                copy.setAttributeNode(it.cloneNode(true) as Attr)
            }
        return copy
    }
}
