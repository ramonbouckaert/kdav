package io.bouckaert.kdav.protocol.reserved

import io.bouckaert.kdav.protocol.condition.checkPreconditions
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.notFound
import io.bouckaert.kdav.protocol.http.respondDocument
import io.bouckaert.kdav.protocol.listing.ListingFile
import io.bouckaert.kdav.protocol.listing.ListingFiles
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.protocol.method.SupportedMethods
import io.bouckaert.kdav.protocol.method.respondOptions
import io.bouckaert.kdav.storage.ResourcePath
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.server.response.header

/** The files that belong to the page of a collection, which are the same for everybody. */
internal object PageFileUrls : ReservedUrls {
    override val root: ResourcePath get() = ListingFiles.ROOT

    override suspend fun Exchange.answer(method: DavMethod) {
        val file = ListingFiles.find(target.path)?.takeUnless { target.hasTrailingSlash } ?: notFound()
        when (method.name) {
            HttpMethod.Get, HttpMethod.Head -> send(file)
            else -> respondOptions(SupportedMethods.pageFile)
        }
    }

    private suspend fun Exchange.send(file: ListingFile) {
        call.response.header(HttpHeaders.ETag, file.etag)
        call.response.header(HttpHeaders.CacheControl, ListingFile.CACHING)
        call.checkPreconditions(file.etag)
        call.respondDocument(file.content, file.type)
    }
}
