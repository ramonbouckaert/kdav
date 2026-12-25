package io.bouckaert.kdav.protocol.binding

import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.property.StructuredProperty
import io.bouckaert.kdav.xml.dav

/** The same for every URL of a resource (RFC 5842 section 3.1). */
internal val resourceId = StructuredProperty<Described>(dav("resource-id")) {
    it.id?.let { id -> { element(dav("href"), "urn:uuid:$id") } }
}
