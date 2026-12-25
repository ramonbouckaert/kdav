package io.bouckaert.kdav.protocol.search

import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.failure.forbidden
import io.bouckaert.kdav.protocol.failure.unprocessable
import io.bouckaert.kdav.protocol.http.only
import io.bouckaert.kdav.protocol.http.parseXml
import io.bouckaert.kdav.protocol.http.required
import io.bouckaert.kdav.protocol.http.resultLimit
import io.bouckaert.kdav.protocol.property.PropertyRequest
import io.bouckaert.kdav.protocol.property.propertyNames
import io.bouckaert.kdav.protocol.search.condition.condition
import io.bouckaert.kdav.xml.child
import io.bouckaert.kdav.xml.childElements
import io.bouckaert.kdav.xml.children
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.qName
import org.w3c.dom.Element

/** How many there can be in a search. Everything beneath each of them has to be looked at. */
private const val MAX_SCOPES = 100

internal fun parseSearch(body: ByteArray): SearchRequest {
    val root = parseXml(body)
    val isDiscovery = root.qName == dav("query-schema-discovery")
    if (!isDiscovery && root.qName != dav("searchrequest")) badRequest()
    val query = root.childElements.singleOrNull() ?: badRequest()
    if (query.qName != BASIC_SEARCH) forbidden("search-grammar-supported")
    val scopes = query.child(dav("from"))?.children(dav("scope")).orEmpty()
        .ifEmpty { badRequest() }.map { it.searchScope() }
    if (scopes.size > MAX_SCOPES) unprocessable()
    if (isDiscovery) return SearchRequest.Discovery(scopes)
    return SearchRequest.Query(
        scopes,
        properties = query.required("select").selection(),
        condition = query.child(dav("where"))?.condition(),
        order = query.child(dav("orderby"))?.let { SortOrder(it) },
        limit = query.resultLimit(),
    )
}

private fun Element.searchScope() = SearchRequest.Scope(
    only("href").textContent.trim(),
    depth = when (child(dav("depth"))?.textContent?.trim()) {
        "0" -> 0
        "1" -> 1
        "infinity" -> Int.MAX_VALUE
        else -> badRequest()
    },
)

private fun Element.selection(): PropertyRequest {
    val selection = only("prop", "allprop")
    return if (selection.localName == "prop") PropertyRequest.Only(selection.propertyNames())
    else PropertyRequest.All(emptySet())
}
