package io.bouckaert.kdav.protocol.search

import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.failure.forbidden
import io.bouckaert.kdav.protocol.failure.unprocessable
import io.bouckaert.kdav.protocol.http.parseXml
import io.bouckaert.kdav.protocol.http.required
import io.bouckaert.kdav.protocol.property.PropertyRequest
import io.bouckaert.kdav.protocol.property.propertyNames
import io.bouckaert.kdav.protocol.search.condition.condition
import io.bouckaert.kdav.xml.child
import io.bouckaert.kdav.xml.childElements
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
    val scopes = query.child(dav("from"))?.childElements.orEmpty().filter { it.qName == dav("scope") }
        .ifEmpty { badRequest() }.map { it.searchScope() }
    if (scopes.size > MAX_SCOPES) unprocessable()
    if (isDiscovery) return SearchRequest.Discovery(scopes)
    return SearchRequest.Query(
        scopes,
        properties = query.required("select").selection(),
        condition = query.child(dav("where"))?.condition(),
        order = query.child(dav("orderby"))?.let { SortOrder(it) },
        limit = query.child(dav("limit"))?.required("nresults")?.count() ?: Int.MAX_VALUE,
    )
}

private fun Element.searchScope() = SearchScope(
    childElements.singleOrNull { it.qName == dav("href") }?.textContent?.trim() ?: badRequest(),
    depth = when (child(dav("depth"))?.textContent?.trim()) {
        "0" -> 0
        "1" -> 1
        "infinity" -> Int.MAX_VALUE
        else -> badRequest()
    },
    includesVersions = child(dav("include-versions")) != null,
)

private fun Element.selection(): PropertyRequest {
    val selection = childElements.singleOrNull { it.qName == dav("prop") || it.qName == dav("allprop") } ?: badRequest()
    return if (selection.localName == "prop") PropertyRequest.Only(selection.propertyNames())
    else PropertyRequest.All(emptySet())
}

/** Also for numbers that are too big, because there cannot be so many of anything. */
private fun Element.count(): Int {
    val text = textContent.trim()
    if (text.isEmpty() || text.any { it !in '0'..'9' }) badRequest()
    return text.toIntOrNull() ?: Int.MAX_VALUE
}
