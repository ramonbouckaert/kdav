package io.bouckaert.kdav.protocol.lock

import io.bouckaert.kdav.protocol.property.LiveProperty
import io.bouckaert.kdav.protocol.property.StructuredProperty
import io.bouckaert.kdav.protocol.resource.LocatedResource
import io.bouckaert.kdav.xml.dav

internal val LOCK_DISCOVERY = dav("lockdiscovery")

/** What RFC 4918 section 15 defines for locks. Versions never change, so there is no reason to lock them. */
internal val lockProperties: List<LiveProperty<LocatedResource>> = listOf(
    StructuredProperty(LOCK_DISCOVERY, isInAll = true) { { activeLocks(it.resource.locks, it.urls) } },
    StructuredProperty(dav("supportedlock"), isInAll = true) { { if (it.version == null) supportedLocks() } },
)
