package io.bouckaert.kdav.protocol.content

import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.http.parseContentType
import io.bouckaert.kdav.protocol.http.receiveBody
import io.bouckaert.kdav.protocol.property.file.OC_MTIME
import io.bouckaert.kdav.protocol.property.file.fileTime
import io.bouckaert.kdav.protocol.property.file.isKeptBy
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.Upload
import io.bouckaert.kdav.xml.CONTENT_LANGUAGE
import io.bouckaert.kdav.xml.davElement
import io.bouckaert.kdav.xml.isContentLanguage
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header

/** The file in the body of a request, and what the headers say about it. */
internal class UploadRequest(call: ApplicationCall) {
    val upload: Upload

    init {
        // Storing a fragment as if it were the whole would corrupt the resource (RFC 9110 section 14.5).
        if (HttpHeaders.ContentRange in call.request.headers) badRequest()
        val contentType = call.request.headers[HttpHeaders.ContentType]
        if (contentType != null && parseContentType(contentType) == null) badRequest()
        val language = call.request.headers[HttpHeaders.ContentLanguage]
        if (language != null && !isContentLanguage(language)) badRequest()
        val properties = listOfNotNull(language).associate { CONTENT_LANGUAGE to davElement(CONTENT_LANGUAGE, it) }
        upload = Upload(contentType, properties, call.request.headers.fileTime?.time) { call.receiveBody(it) }
    }
}

/** Tells a client that asked for it that the [resource] it has uploaded or updated has its modification time. */
internal fun ApplicationCall.confirmTime(resource: Resource) {
    if (request.headers.isKeptBy(resource)) response.header(OC_MTIME, "accepted")
}
