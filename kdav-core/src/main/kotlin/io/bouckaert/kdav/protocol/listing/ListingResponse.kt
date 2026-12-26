package io.bouckaert.kdav.protocol.listing

import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.exchange.contentLocation
import io.bouckaert.kdav.protocol.http.respondHead
import io.bouckaert.kdav.protocol.resource.pageContentType
import io.bouckaert.kdav.storage.Member
import io.bouckaert.kdav.storage.Resource
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.httpMethod
import io.ktor.server.response.header
import io.ktor.server.response.respondBytesWriter
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeStringUtf8
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

private val versions = ListingVersions()

/**
 * Sends a page for browsers, while the collection is still being read. It has no length, entity tag or date: RFC 4918
 * section 15 would want the first two as properties of the collection too, and the date of a collection does not change
 * with the files in it.
 */
internal suspend fun Exchange.sendListing(collection: Resource) {
    contentLocation(isCollection = true)
    val listing = listing(collection)
    respondInParts(caching = "private, no-cache") { // it is for this user, and soon outdated
        if (listing.isSorted) return@respondInParts sendSorted(listing)
        // If the collection cannot be read, this fails before the response starts, so that it can still set the status.
        store.membersInParts(target.path) { parts ->
            call.respondBytesWriter(pageContentType) {
                writeStringUtf8(listing.start)
                flush() // the browser can get the style and the script in the meantime
                writeRows(listing, parts, known = null)
                writeStringUtf8(listing.end)
            }
        }
    }
}

private suspend fun Exchange.sendSorted(listing: Listing) {
    val members = store.members(target.path)
    val rows = withContext(Dispatchers.IO) { listing.sortedRows(members) }
    call.respondBytesWriter(pageContentType) {
        writeStringUtf8(listing.start)
        listing.parentRow?.let { writeStringUtf8(it) }
        for (row in rows) writeStringUtf8(row)
        writeStringUtf8(listing.end)
    }
}

/**
 * Sends only the rows of that page, which its script asks for when something may have changed. If the script says which
 * version it has, and kdav still remembers that, it gets only what is different.
 */
internal suspend fun Exchange.sendRows(collection: Resource) {
    val listing = listing(collection)
    val known = call.request.queryParameters["since"]?.let { versions.find(it) }
    respondInParts(caching = "no-store") { // the script itself keeps them
        store.membersInParts(target.path) { parts ->
            call.respondBytesWriter(pageContentType) { writeRows(listing, parts, known) }
        }
    }
}

/** Runs [answer], which sends a page, unless the client only wants to know the headers. */
private suspend fun Exchange.respondInParts(caching: String, answer: suspend () -> Unit) {
    call.response.header(HttpHeaders.CacheControl, caching)
    call.response.header("X-Accel-Buffering", "no") // or nginx would keep the start until there is more
    // Another site could show the page as its own, and trick people into clicking on something here.
    call.response.header("Content-Security-Policy", "frame-ancestors 'self'")
    if (call.request.httpMethod != HttpMethod.Head) return answer()
    call.respondHead(HttpStatusCode.OK, pageContentType, length = null)
}

private fun Exchange.listing(collection: Resource) =
    Listing(urls, user, target.path, collection, target.hasTrailingSlash, call.request.queryParameters)

/** Writes the rows for each of the [parts] as soon as that is there. If the client is slow, this waits for it. */
private suspend fun ByteWriteChannel.writeRows(listing: Listing, parts: Flow<List<Member>>, known: LongArray?) {
    val rows = ListingRows(known)
    val unsent = StringBuilder()
    suspend fun send() {
        writeStringUtf8(unsent.toString())
        flush()
        unsent.clear()
    }
    listing.parentRow?.let { rows.add(it, unsent) }
    parts.collect { members ->
        // What the user may do is looked up in here.
        withContext(Dispatchers.IO) { for (row in listing.rows(members)) rows.add(row, unsent) }
        send()
    }
    rows.finish(unsent, versions)
    send()
}
