package io.bouckaert.kdav.protocol.content

import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.http.parseContentType
import io.bouckaert.kdav.protocol.http.receiveBody
import io.bouckaert.kdav.protocol.property.file.updateTime
import io.bouckaert.kdav.storage.Upload
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header

/** The media type of an [UpdateRequest]. */
private val partialUpdate = ContentType("application", "x-sabredav-partialupdate")

/**
 * A part of a file in the body of a request, in the format that [SabreDAV](https://sabre.io/dav/http-patch/) has made
 * up for this. The media type is that of the format, so it says nothing about the file (RFC 5789 section 2).
 */
internal class UpdateRequest(private val call: ApplicationCall) {
    val upload: Upload

    init {
        val type = call.request.headers[HttpHeaders.ContentType]?.let { parseContentType(it) }
        if (type?.withoutParameters() != partialUpdate) {
            call.acceptPatch() // RFC 5789 section 2.2
            throw DavException(HttpStatusCode.UnsupportedMediaType)
        }
        val header = call.request.headers.getAll("X-Update-Range")?.singleOrNull()
        val range = header?.let { parseUpdateRange(it) } ?: badRequest()
        upload = Upload(modified = call.request.headers.updateTime?.time, offset = range.offset) { sink ->
            // Only now, because a client does not have to say in advance how long the body is.
            if (!range.fits(call.receiveBody(sink))) throw DavException(HttpStatusCode.RequestedRangeNotSatisfiable)
        }
    }
}

/** Says that PATCH works on the target, with an [UpdateRequest] (RFC 5789 section 3.1). */
internal fun ApplicationCall.acceptPatch() = response.header("Accept-Patch", partialUpdate.toString())
