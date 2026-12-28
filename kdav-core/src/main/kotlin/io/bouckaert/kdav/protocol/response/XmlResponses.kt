package io.bouckaert.kdav.protocol.response

import io.bouckaert.kdav.protocol.compression.WrittenContent
import io.bouckaert.kdav.protocol.compression.negotiateCoding
import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.protocol.http.respondDocument
import io.bouckaert.kdav.xml.Write
import io.bouckaert.kdav.xml.XmlWriter
import io.bouckaert.kdav.xml.dav
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.withCharset
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond

private val xmlContentType = ContentType.Application.Xml.withCharset(Charsets.UTF_8)

/** Answers with a document whose root is the `DAV:` element [root]. */
internal suspend fun ApplicationCall.respondXml(status: HttpStatusCode, root: String, content: Write) =
    respondDocument(buildString { XmlWriter(this).document(root, content) }.toByteArray(), xmlContentType, status)

/** Answers with a `DAV:multistatus`, which is sent while [content] writes it. That can wait for the file system. */
internal suspend fun ApplicationCall.respondMultiStatus(content: suspend MultiStatus.() -> Unit) {
    val coding = negotiateCoding(xmlContentType)
    respond(WrittenContent(xmlContentType, HttpStatusCode.MultiStatus, coding) { MultiStatus(this).send(content) })
}

internal suspend fun ApplicationCall.respondError(error: DavException) {
    if (error.condition == null) return respond(error.status)
    respondXml(error.status, "error") {
        error.methodCondition?.let { element(dav(it)) {} }
        element(dav(error.condition)) { error.details(this) }
    }
}
