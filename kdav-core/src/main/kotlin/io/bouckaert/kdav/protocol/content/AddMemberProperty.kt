package io.bouckaert.kdav.protocol.content

import io.bouckaert.kdav.protocol.property.StructuredProperty
import io.bouckaert.kdav.protocol.property.href
import io.bouckaert.kdav.protocol.resource.LocatedResource
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.href

/** The URL to POST new members to, which is the collection's own (RFC 5995 section 3.2.1). */
internal val addMember = StructuredProperty<LocatedResource>(dav("add-member")) {
    if (it.isCollection) { { href(it.href) } } else null
}
