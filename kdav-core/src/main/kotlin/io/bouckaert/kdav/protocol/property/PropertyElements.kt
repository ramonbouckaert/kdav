package io.bouckaert.kdav.protocol.property

import io.bouckaert.kdav.protocol.response.propstat
import io.bouckaert.kdav.xml.Write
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
    fun write(name: QName): Write? {
        val write = resource.property(name) ?: return null
        return if (request == PropertyRequest.Names) { { element(name) } } else write
    }
    val found = wanted.mapNotNull { name -> write(name)?.let { name to it } }.toMap()
    propstats(found, if (omitMissing) emptySet() else request.named - found.keys)
}

/** Writes the `DAV:propstat` elements for the properties that were [found], and for those that are [missing]. */
internal fun XmlWriter.propstats(found: Map<QName, Write>, missing: Collection<QName>) {
    if (found.isNotEmpty() || missing.isEmpty()) propstat(HttpStatusCode.OK) { found.values.forEach { it() } }
    if (missing.isNotEmpty()) propstat(HttpStatusCode.NotFound) { missing.forEach { element(it) } }
}
