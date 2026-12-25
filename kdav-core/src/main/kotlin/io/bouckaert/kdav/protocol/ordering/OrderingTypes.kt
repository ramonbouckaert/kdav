package io.bouckaert.kdav.protocol.ordering

import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.property.StructuredProperty
import io.bouckaert.kdav.protocol.resource.LocatedResource
import io.bouckaert.kdav.uri.UNORDERED
import io.bouckaert.kdav.uri.isOrderingType
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.href

internal const val ORDERING_TYPE_HEADER = "Ordering-Type"
internal val ORDERING_TYPE = dav("ordering-type")

/** RFC 3648 section 4.1.1. */
internal val orderingType = StructuredProperty<LocatedResource>(ORDERING_TYPE) {
    if (it.isCollection) { { href(it.resource.orderingType ?: UNORDERED) } } else null
}

/** The ordering type that [uri] in a request stands for, or null for a collection that is not to be ordered. */
internal fun parseOrderingType(uri: String): String? = when {
    uri.equals(UNORDERED, ignoreCase = true) -> null
    isOrderingType(uri) -> uri
    else -> badRequest()
}
