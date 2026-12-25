package io.bouckaert.kdav.xml

import org.w3c.dom.Attr
import org.w3c.dom.Element
import javax.xml.namespace.QName

internal val Element.qName: QName get() = QName(namespaceURI.orEmpty(), localName)

internal val Element.childElements: List<Element>
    get() = (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }

internal fun Element.child(name: QName): Element? = childElements.firstOrNull { it.qName == name }

internal fun Element.children(name: QName): List<Element> = childElements.filter { it.qName == name }

internal val Element.attributeList: List<Attr>
    get() = (0 until attributes.length).map { attributes.item(it) as Attr }
