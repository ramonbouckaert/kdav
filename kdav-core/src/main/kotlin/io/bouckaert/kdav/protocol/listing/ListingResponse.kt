package io.bouckaert.kdav.protocol.listing

import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.exchange.contentLocation
import io.bouckaert.kdav.protocol.http.respondHead
import io.bouckaert.kdav.protocol.resource.pageContentType
import io.bouckaert.kdav.storage.Resource
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.httpMethod
import io.ktor.server.response.header
import io.ktor.server.response.respondBytesWriter
import io.ktor.utils.io.writeStringUtf8
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Sends a page for browsers. It has no length, entity tag or date: RFC 4918 section 15 would want the first two as
 * properties of the collection too, and the date of a collection does not change with the files in it.
 */
internal suspend fun Exchange.sendListing(collection: Resource) {
    contentLocation(isCollection = true)
    call.response.header(HttpHeaders.CacheControl, "private, no-cache") // it is for this user, and soon outdated
    // Another site could show the page as its own, and trick people into clicking on something here.
    call.response.header("Content-Security-Policy", "frame-ancestors 'self'")
    if (call.request.httpMethod == HttpMethod.Head) {
        return call.respondHead(HttpStatusCode.OK, pageContentType, length = null)
    }
    // Listed before the response starts, so that a failure can still set the status.
    val members = store.members(target.path)
    val listing = Listing(urls, user, target.path, collection, members, call.request.queryParameters)
    val page = withContext(Dispatchers.IO) { buildString { listing.writeTo(this) } }
    call.respondBytesWriter(pageContentType) { writeStringUtf8(page) }
}
