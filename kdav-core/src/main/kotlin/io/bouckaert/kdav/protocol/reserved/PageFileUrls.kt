package io.bouckaert.kdav.protocol.reserved

import io.bouckaert.kdav.protocol.condition.checkPreconditions
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.notFound
import io.bouckaert.kdav.protocol.http.respondHead
import io.bouckaert.kdav.protocol.listing.ListingFile
import io.bouckaert.kdav.protocol.listing.ListingFiles
import io.bouckaert.kdav.protocol.method.ComplianceClasses
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.protocol.method.SupportedMethods
import io.bouckaert.kdav.protocol.method.respondOptions
import io.bouckaert.kdav.storage.ResourcePath
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes

/** The files that belong to the page of a collection, which are the same for everybody. */
internal object PageFileUrls : ReservedUrls {
    override val root: ResourcePath get() = ListingFiles.ROOT

    override suspend fun Exchange.answer(method: DavMethod) {
        val file = ListingFiles.find(target.path)?.takeUnless { target.hasTrailingSlash } ?: notFound()
        when (method.name) {
            HttpMethod.Get, HttpMethod.Head -> send(file, isHead = method.name == HttpMethod.Head)
            else -> respondOptions(SupportedMethods.pageFile) {
                ComplianceClasses.outsideStore(canHaveVersions = false)
            }
        }
    }

    private suspend fun Exchange.send(file: ListingFile, isHead: Boolean) {
        call.response.header(HttpHeaders.ETag, file.etag)
        call.response.header(HttpHeaders.CacheControl, ListingFile.CACHING)
        call.checkPreconditions(file.etag)
        if (isHead) call.respondHead(HttpStatusCode.OK, file.type, file.content.size.toLong())
        else call.respondBytes(file.content, file.type)
    }
}
