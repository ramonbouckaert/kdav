package io.bouckaert.kdav.protocol.listing

import io.bouckaert.kdav.protocol.condition.checkPreconditions
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.exchange.contentLocation
import io.bouckaert.kdav.protocol.http.respondHead
import io.bouckaert.kdav.protocol.resource.pageContentType
import io.bouckaert.kdav.storage.Resource
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.httpMethod
import io.ktor.server.response.header
import io.ktor.server.response.respondBytesWriter
import io.ktor.utils.io.writeStringUtf8
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the script calls the way in which [ListingRows.writeChangesTo] shortens a list (RFC 3229 section 10.1). */
private const val CHANGES = "kdav-rows"

private val imUsed = HttpStatusCode(226, "IM Used")

private val versions = ListingVersions()

/**
 * Sends a page for browsers. It has no length, entity tag or date: RFC 4918 section 15 would want the first two as
 * properties of the collection too, and the date of a collection does not change with the files in it.
 */
internal suspend fun Exchange.sendListing(collection: Resource) {
    contentLocation(isCollection = true)
    call.response.header(HttpHeaders.CacheControl, "private, no-cache") // it is for this user, and soon outdated
    restrictFrames()
    if (call.request.httpMethod == HttpMethod.Head) {
        return call.respondHead(HttpStatusCode.OK, pageContentType, length = null)
    }
    // Listed before the response starts, so that a failure can still set the status.
    val page = list(collection) { listing -> buildString { listing.writeTo(this) } }
    call.respondBytesWriter(pageContentType) { writeStringUtf8(page) }
}

/**
 * Sends only the rows of that page, which its script asks for when something may have changed. They have a URL of their
 * own, and so an entity tag that is not a property of the collection. With that, the script gets them only if they are
 * different from those that it has, and then only what is different, if kdav still remembers those (RFC 3229).
 */
internal suspend fun Exchange.sendRows(collection: Resource) {
    call.response.header(HttpHeaders.CacheControl, "no-store") // the script itself keeps them
    restrictFrames()
    val rows = list(collection) { it.rows }
    call.response.header(HttpHeaders.ETag, rows.etag)
    call.checkPreconditions(rows.etag)
    if (call.request.httpMethod == HttpMethod.Head) {
        return call.respondHead(HttpStatusCode.OK, pageContentType, length = null)
    }
    val base = call.knownVersion()
    if (base == null) {
        call.respondBytesWriter(pageContentType) { writeStringUtf8(buildString { rows.writeTo(this) }) }
        return
    }
    val (version, hashes) = base
    call.response.header("IM", CHANGES)
    call.response.header("Delta-Base", "\"$version\"")
    val changes = buildString { rows.writeChangesTo(this, hashes) }
    call.respondBytesWriter(pageContentType, imUsed) { writeStringUtf8(changes) }
}

/** A list that the client has and that kdav remembers, if the client wants only what is different from that. */
private fun ApplicationCall.knownVersion(): Pair<String, LongArray>? {
    val accepted = request.headers["A-IM"]?.split(',')?.map { it.trim() }.orEmpty()
    if (CHANGES !in accepted) return null
    return request.headers[HttpHeaders.IfNoneMatch]?.split('"').orEmpty()
        .firstNotNullOfOrNull { version -> versions.find(version)?.let { version to it } }
}

/** Another site could show the page as its own, and trick people into clicking on something here. */
private fun Exchange.restrictFrames() = call.response.header("Content-Security-Policy", "frame-ancestors 'self'")

private suspend fun <T> Exchange.list(collection: Resource, use: (Listing) -> T): T {
    val members = store.members(target.path)
    return withContext(Dispatchers.IO) {
        val parameters = call.request.queryParameters
        val listing = Listing(urls, user, target.path, collection, target.hasTrailingSlash, members, parameters)
        versions.remember(listing.rows)
        use(listing)
    }
}
