package io.bouckaert.kdav.protocol.property.update

import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.http.MAX_XML_BODY
import io.bouckaert.kdav.protocol.http.detachFromRequest
import io.bouckaert.kdav.protocol.http.parseXml
import io.bouckaert.kdav.xml.Detacher
import io.bouckaert.kdav.xml.childElements
import io.bouckaert.kdav.xml.children
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.qName
import io.ktor.http.HttpStatusCode
import org.w3c.dom.Element

/** The changes in a PROPPATCH body, in document order. */
internal fun parseProppatch(body: ByteArray): List<PropertyChange> {
    val root = parseXml(body, "propertyupdate")
    val detacher = Detacher(MAX_XML_BODY)
    val changes = root.childElements.flatMap { instruction ->
        when (instruction.qName) {
            dav("set") -> instruction.settings(detacher)
            dav("remove") -> instruction.properties().map { PropertyChange(it.qName, null) }
            else -> emptyList()
        }
    }
    return changes.ifEmpty { badRequest() }
}

/** The properties to set in the body of an extended MKCOL (RFC 5689), in document order. */
internal fun parseMkcol(body: ByteArray): List<PropertyChange> {
    val root = parseXml(body)
    // Section 3 reserves other root elements for the future.
    if (root.qName != dav("mkcol")) throw DavException(HttpStatusCode.UnsupportedMediaType)
    val detacher = Detacher(MAX_XML_BODY)
    return root.children(dav("set")).flatMap { it.settings(detacher) }
}

/** What this `set` element says. */
private fun Element.settings(detacher: Detacher): List<PropertyChange> =
    properties().map { PropertyChange(it.qName, detacher.detachFromRequest(it)) }

private fun Element.properties(): List<Element> =
    children(dav("prop")).flatMap { it.childElements }
