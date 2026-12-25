package io.bouckaert.kdav.protocol.property

import io.bouckaert.kdav.xml.dav

/** RFC 3253 section 3.1.4. */
internal val supportedLiveProperties = StructuredProperty<Described>(dav("supported-live-property-set")) {
    {
        for (name in it.liveNames) {
            element(dav("supported-live-property")) { element(dav("prop")) { element(name) } }
        }
    }
}
