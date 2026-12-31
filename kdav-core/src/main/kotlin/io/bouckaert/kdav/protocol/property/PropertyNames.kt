package io.bouckaert.kdav.protocol.property

import io.bouckaert.kdav.xml.dav
import javax.xml.namespace.QName

internal val RESOURCE_TYPE = dav("resourcetype")
internal val DISPLAY_NAME = dav("displayname")

/** For what no standard has, and nobody else either. */
private const val KDAV_NAMESPACE = "tag:bouckaert.io,2026:kdav"

/** The element with this [name] that only kdav has. */
internal fun kdav(name: String): QName = QName(KDAV_NAMESPACE, name)

/**
 * The last part of the path, without any encoding. This is kdav's own property. A search can only be about properties
 * (RFC 5323 section 5.5), and no standard one has the name: `displayname` is whatever a client has set.
 */
internal val NAME = kdav("name")

/**
 * When a resource was last changed, as exactly as the file system knows it, in the format of `creationdate`. This is
 * kdav's own property too, because `getlastmodified` has only seconds. Clients can set it for files.
 */
internal val MODIFIED = kdav("modified")
