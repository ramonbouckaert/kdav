package io.bouckaert.kdav.protocol.search

import io.bouckaert.kdav.protocol.property.StructuredProperty
import io.bouckaert.kdav.protocol.resource.LocatedResource
import io.bouckaert.kdav.xml.dav

/** The only query grammar, which every server must support (RFC 5323 section 5). */
internal val BASIC_SEARCH = dav("basicsearch")

/** For the `DASL` header (RFC 5323 section 3.2). */
internal const val GRAMMARS = "<DAV:basicsearch>"

/** RFC 5323 section 3.3. SEARCH works on everything except a version. */
internal val supportedGrammars = StructuredProperty<LocatedResource>(dav("supported-query-grammar-set")) {
    if (it.version != null) null
    else { { element(dav("supported-query-grammar")) { element(dav("grammar")) { element(BASIC_SEARCH) } } } }
}
