package io.bouckaert.kdav.storage

import io.bouckaert.kdav.uri.UriReference

/**
 * Makes a resource a redirect reference (RFC 4437): requests for it are sent on to [target], which is a URI, or
 * relative to the URL of the resource itself.
 */
public data class Redirect(public val target: String, public val isPermanent: Boolean) {
    init {
        require(UriReference.parse(target) != null) { "Illegal URI" }
    }
}
