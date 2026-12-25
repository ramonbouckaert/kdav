package io.bouckaert.kdav.protocol.property

import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.http.parseXml
import io.bouckaert.kdav.xml.child
import io.bouckaert.kdav.xml.childElements
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.qName
import org.w3c.dom.Element
import javax.xml.namespace.QName

/** What the [body] of a PROPFIND asks for. Without one, that is everything (RFC 4918 section 9.1). */
internal fun parsePropfind(body: ByteArray): PropertyRequest {
    if (body.isEmpty()) return PropertyRequest.All(emptySet())
    val root = parseXml(body, "propfind")
    val prop = root.child(dav("prop"))
    val requests = listOfNotNull(
        prop?.let { PropertyRequest.Only(it.propertyNames()) },
        root.child(dav("propname"))?.let { PropertyRequest.Names },
        root.child(dav("allprop"))?.let {
            PropertyRequest.All(root.child(dav("include"))?.propertyNames().orEmpty())
        },
    )
    return requests.singleOrNull() ?: badRequest()
}

/** The names of the properties that the `DAV:prop` in this element asks for, or null if it has none. */
internal fun Element.requestedProperties(): Set<QName>? = child(dav("prop"))?.propertyNames()

/** The names of the properties in a `DAV:prop` element. */
internal fun Element.propertyNames(): Set<QName> = childElements.mapTo(LinkedHashSet()) { it.qName }
