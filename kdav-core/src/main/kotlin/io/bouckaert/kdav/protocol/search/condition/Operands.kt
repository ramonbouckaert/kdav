package io.bouckaert.kdav.protocol.search.condition

import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.property.requestedProperties
import org.w3c.dom.Element
import javax.xml.namespace.QName

/** The only property that is named in this part of a query. */
internal fun Element.property(): QName = requestedProperties()?.singleOrNull() ?: badRequest()

/** RFC 5323 section 5.18. By default, case matters. */
internal val Element.isCaseless: Boolean
    get() = when (getAttribute("caseless")) {
        "yes" -> true
        "no", "" -> false
        else -> badRequest()
    }
