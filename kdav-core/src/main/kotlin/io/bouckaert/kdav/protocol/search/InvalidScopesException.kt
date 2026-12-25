package io.bouckaert.kdav.protocol.search

import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.protocol.response.response
import io.bouckaert.kdav.protocol.response.status
import io.bouckaert.kdav.xml.Write
import io.ktor.http.HttpStatusCode

/** Some of the scopes cannot be searched: these, with the reason. */
internal class InvalidScopesException(private val scopes: List<Pair<SearchScope, HttpStatusCode>>) :
    DavException(HttpStatusCode.Conflict, "search-scope-valid") {
    override val details: Write
        get() = { for ((scope, status) in scopes) response(scope.href) { status(status) } }
}
