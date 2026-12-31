package io.bouckaert.kdav.protocol.property

import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.http.parseXml
import io.bouckaert.kdav.xml.child
import io.bouckaert.kdav.xml.childElements
import io.bouckaert.kdav.xml.children
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.qName
import org.w3c.dom.Element
import javax.xml.namespace.QName

/** What the [body] of a PROPFIND asks for. Without one, that is everything (RFC 4918 section 9.1). */
internal fun parsePropfind(body: ByteArray): PropfindRequest {
    if (body.isEmpty()) return PropfindRequest(PropertyRequest.All(emptySet()))
    val root = parseXml(body, "propfind")
    val properties = root.propertyRequest()
    return PropfindRequest(
        properties,
        // Without names of its own, these have the same properties as everything else.
        ofAncestors = root.child(kdav("ancestors"))
            ?.let { ancestors -> ancestors.requestedProperties()?.let { PropertyRequest.Only(it) } ?: properties },
        lists = root.child(kdav("lists"))?.let(::parseLists),
    )
}

private fun parseLists(element: Element) = ListsRequest(
    maxFiles = element.getAttribute("files").toIntOrNull()?.takeIf { it >= 0 } ?: badRequest(),
    isDeep = when (element.getAttribute("depth")) {
        "1" -> false
        "infinity" -> true
        else -> badRequest()
    },
    hrefs = element.children(dav("href")).map { it.textContent.trim() },
)

private fun Element.propertyRequest(): PropertyRequest {
    val prop = child(dav("prop"))
    val requests = listOfNotNull(
        prop?.let { PropertyRequest.Only(it.propertyNames()) },
        child(dav("propname"))?.let { PropertyRequest.Names },
        child(dav("allprop"))?.let {
            PropertyRequest.All(child(dav("include"))?.propertyNames().orEmpty())
        },
    )
    return requests.singleOrNull() ?: badRequest()
}

/** The names of the properties that the `DAV:prop` in this element asks for, or null if it has none. */
internal fun Element.requestedProperties(): Set<QName>? = child(dav("prop"))?.propertyNames()

/** The names of the properties in a `DAV:prop` element. */
internal fun Element.propertyNames(): Set<QName> = childElements.mapTo(LinkedHashSet()) { it.qName }
