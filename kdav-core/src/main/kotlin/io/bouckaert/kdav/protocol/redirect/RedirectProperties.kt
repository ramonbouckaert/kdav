package io.bouckaert.kdav.protocol.redirect

import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.property.LiveProperty
import io.bouckaert.kdav.protocol.property.StructuredProperty
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.href

internal val REF_TARGET = dav("reftarget")
internal val REDIRECT_LIFETIME = dav("redirect-lifetime")
internal val PERMANENT = dav("permanent")
internal val TEMPORARY = dav("temporary")

/** What RFC 4437 section 13 defines. */
internal val redirectProperties: List<LiveProperty<Described>> = listOf(
    StructuredProperty(REF_TARGET) { it.redirect?.let { redirect -> { href(redirect.target) } } },
    StructuredProperty(REDIRECT_LIFETIME) {
        it.redirect?.let { redirect -> { element(if (redirect.isPermanent) PERMANENT else TEMPORARY) } }
    },
)
