package io.bouckaert.kdav.protocol.property

import io.bouckaert.kdav.xml.dav
import javax.xml.namespace.QName

internal val RESOURCE_TYPE = dav("resourcetype")
internal val DISPLAY_NAME = dav("displayname")

/**
 * The last part of the path, without any encoding. This is kdav's own property. A search can only be about properties
 * (RFC 5323 section 5.5), and no standard one has the name: `displayname` is whatever a client has set.
 */
internal val NAME = QName("tag:bouckaert.io,2026:kdav", "name")
