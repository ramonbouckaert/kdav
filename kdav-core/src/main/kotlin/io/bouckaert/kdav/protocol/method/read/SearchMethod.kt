package io.bouckaert.kdav.protocol.method.read

import io.bouckaert.kdav.protocol.answer.respondAnswers
import io.bouckaert.kdav.protocol.answer.unreadable
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.http.SEARCH
import io.bouckaert.kdav.protocol.http.receiveXml
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.property.href
import io.bouckaert.kdav.protocol.property.properties
import io.bouckaert.kdav.protocol.response.respondMultiStatus
import io.bouckaert.kdav.protocol.response.response
import io.bouckaert.kdav.protocol.response.status
import io.bouckaert.kdav.protocol.search.BasicSearchSchema
import io.bouckaert.kdav.protocol.search.Search
import io.bouckaert.kdav.protocol.search.SearchPlace
import io.bouckaert.kdav.protocol.search.SearchRequest
import io.bouckaert.kdav.protocol.search.parseSearch
import io.bouckaert.kdav.protocol.search.searchPlaces
import io.bouckaert.kdav.xml.dav
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.header

/** Finds resources by their properties (RFC 5323 section 2). Queries can have in them what the [schema] says. */
internal class SearchMethod(private val schema: BasicSearchSchema) : DavMethod {
    override val name = SEARCH

    override suspend fun Exchange.answer() {
        val arbiter = findReadable()
        val request = parseSearch(call.receiveXml())
        val places = searchPlaces(request.scopes)
        call.response.header(HttpHeaders.CacheControl, "no-store")
        when (request) {
            is SearchRequest.Discovery -> describe(places)
            is SearchRequest.Query -> search(request, places, arbiter)
        }
    }

    private suspend fun Exchange.describe(places: List<SearchPlace>) = call.respondMultiStatus {
        for (place in places) response(place.resource.href) {
            status(HttpStatusCode.OK)
            element(dav("query-schema")) { schema.writeTo(this) }
        }
    }

    /** The [arbiter] is what was asked, which also says if this is not everything. */
    private suspend fun Exchange.search(query: SearchRequest.Query, places: List<SearchPlace>, arbiter: Described) =
        respondAnswers { style ->
            val isComplete = Search(resources, query, places).run { found ->
                response(found.href) {
                    if (found.isReadable) properties(query.properties, found, style.omitsMissing)
                    else unreadable(found, query.properties.named)
                }
            }
            if (!isComplete) response(arbiter.href) { status(HttpStatusCode.InsufficientStorage) }
        }
}
