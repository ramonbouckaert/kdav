package io.bouckaert.kdav.protocol.report

import io.bouckaert.kdav.xml.childElements
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.qName
import org.w3c.dom.Element

/** Every URL in this property, as the `DAV:href` element that has it. */
internal fun Element.hrefs(): List<Element> =
    childElements.flatMap { if (it.qName == dav("href")) listOf(it) else it.hrefs() }
