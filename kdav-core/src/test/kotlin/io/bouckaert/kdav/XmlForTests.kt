package io.bouckaert.kdav

import io.bouckaert.kdav.xml.Detacher
import org.w3c.dom.Element
import javax.xml.namespace.QName
import io.bouckaert.kdav.protocol.http.parseXml as parse
import io.bouckaert.kdav.xml.child as findChild
import io.bouckaert.kdav.xml.childElements as elements
import io.bouckaert.kdav.xml.dav as inDav
import io.bouckaert.kdav.xml.qName as name

// What tests need of kdav's own XML functions, which are in several packages.

internal fun dav(name: String): QName = inDav(name)

internal fun parseXml(body: ByteArray): Element = parse(body)

internal val Element.qName: QName get() = name

internal val Element.childElements: List<Element> get() = elements

internal fun Element.child(name: QName): Element? = findChild(name)

internal fun Element.detached(): Element = checkNotNull(Detacher(Long.MAX_VALUE).detach(this))
