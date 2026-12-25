package io.bouckaert.kdav.uri

/** The ordering type of a collection whose members are in no particular order. */
internal const val UNORDERED = "DAV:unordered"

/** Whether [uri] can be the ordering type of a collection that is ordered (RFC 3648 section 4.1.1). */
internal fun isOrderingType(uri: String): Boolean =
    UriReference.parse(uri)?.isAbsolute == true && !uri.equals(UNORDERED, ignoreCase = true)
