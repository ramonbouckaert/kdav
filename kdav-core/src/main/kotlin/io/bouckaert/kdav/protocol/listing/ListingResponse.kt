package io.bouckaert.kdav.protocol.listing

import io.bouckaert.kdav.compression.Coding
import io.bouckaert.kdav.protocol.compression.AnswerBody
import io.bouckaert.kdav.protocol.compression.WrittenContent
import io.bouckaert.kdav.protocol.compression.negotiateCoding
import io.bouckaert.kdav.protocol.condition.checkPreconditionsOfRead
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.exchange.contentLocation
import io.bouckaert.kdav.protocol.http.respondInParts
import io.bouckaert.kdav.protocol.resource.pageContentType
import io.bouckaert.kdav.storage.Member
import io.bouckaert.kdav.storage.Part
import io.bouckaert.kdav.storage.Resource
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respond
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
    val check = { call.checkPreconditionsOfRead(collection) }
    respondPage(caching = "private, no-cache", check) { coding -> // it is for this user, and soon outdated
        if (listing.isSorted) return@respondPage sendSorted(listing, coding)
        // If the collection cannot be read, this fails before the response starts, so that it can still set the status.
        store.membersInParts(target.path) { parts ->
            call.respondPage(coding) {
                write(listing.start)
                flush() // the browser can get the style and the script in the meantime
                writeRows(listing, parts, known = null)
                write(listing.end)
            }
        }
    }
}

private suspend fun Exchange.sendSorted(listing: Listing, coding: Coding?) {
    val members = store.members(target.path)
    val rows = withContext(Dispatchers.IO) { listing.sortedRows(members) }
    call.respondPage(coding) {
        write(listing.start)
        listing.parentRow?.let { write(it) }
        for (row in rows) write(row)
        write(listing.end)
    }
}

/**
 * Sends only the rows of that page, which its script asks for when something may have changed. If the script says which
 * version it has, and kdav still remembers that, it gets only what is different.
 */
internal suspend fun Exchange.sendRows(collection: Resource) {
    val listing = listing(collection)
    val known = call.request.queryParameters["since"]?.let { versions.find(it) }
    respondPage(caching = "no-store") { coding -> // the script itself keeps them
        store.membersInParts(target.path) { parts -> call.respondPage(coding) { writeRows(listing, parts, known) } }
    }
}

/**
 * Runs [answer], which sends a page and is told how to compress it, unless the client only wants to know the headers or
 * [check] fails.
 */
private suspend fun Exchange.respondPage(
    caching: String,
    check: () -> Unit = {},
    answer: suspend (coding: Coding?) -> Unit,
) {
    // Another site could show the page as its own, and trick people into clicking on something here.
    call.response.header("Content-Security-Policy", "frame-ancestors 'self'")
    val coding = call.negotiateCoding(pageContentType)
    call.respondInParts(pageContentType, caching, coding, check) { answer(coding) }
}

private suspend fun ApplicationCall.respondPage(coding: Coding?, write: suspend AnswerBody.() -> Unit) =
    respond(WrittenContent(pageContentType, HttpStatusCode.OK, coding, write = write))

private fun Exchange.listing(collection: Resource) =
    Listing(urls, user, target.path, collection, target.hasTrailingSlash, call.request.queryParameters)

/** Writes the rows for each of the [parts] as soon as that is there. If the client is slow, this waits for it. */
private suspend fun AnswerBody.writeRows(listing: Listing, parts: Flow<Part<Member>>, known: LongArray?) {
    val rows = ListingRows(known)
    val unsent = StringBuilder()
    suspend fun send() {
        write(unsent.toString())
        flush()
        unsent.clear()
    }
    listing.parentRow?.let { rows.add(it, unsent) }
    parts.collect { part ->
        // What the user may do is looked up in here, so it can wait for the file system.
        for (row in listing.rows(part.items)) rows.add(row, unsent)
        if (!part.isLast) send()
    }
    rows.finish(unsent, versions)
    send()
}
