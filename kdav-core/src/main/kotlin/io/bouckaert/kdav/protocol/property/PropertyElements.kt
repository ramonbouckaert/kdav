package io.bouckaert.kdav.protocol.property

import io.bouckaert.kdav.protocol.response.propstat
import io.bouckaert.kdav.xml.XmlWriter
import io.ktor.http.HttpStatusCode
import javax.xml.namespace.QName

/** Writes the `DAV:propstat` elements that answer [request] for [resource]. */
internal fun XmlWriter.properties(request: PropertyRequest, resource: Described, omitMissing: Boolean) {
    val wanted = when (request) {
        is PropertyRequest.Only -> request.named
        is PropertyRequest.All -> resource.names - resource.namesNotInAll + request.named
        PropertyRequest.Names -> resource.names
    }
    val found = wanted.mapNotNull { name -> resource.property(name)?.let { name to it } }.toMap()
    val missing = if (omitMissing) emptySet() else request.named - found.keys

    if (found.isNotEmpty() || missing.isEmpty()) {
        propstat(HttpStatusCode.OK) {
            for ((name, write) in found) if (request == PropertyRequest.Names) element(name) else write()
        }
    }
    missing(missing)
}

/** Writes the `DAV:propstat` elements for properties that a resource does not have. */
internal fun XmlWriter.missing(names: Collection<QName>) {
    // RFC 3253 section 3.11 has a condition for these, but RFC 4918 section 9.1 the status.
    val (unsupported, undefined) = names.partition { it in unsupportedProperties }
    if (undefined.isNotEmpty()) propstat(HttpStatusCode.NotFound) { undefined.forEach { element(it) } }
    if (unsupported.isNotEmpty()) {
        propstat(HttpStatusCode.NotFound, UNSUPPORTED_PROPERTY) { unsupported.forEach { element(it) } }
    }
}
