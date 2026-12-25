package io.bouckaert.kdav.protocol.response

import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.xml.Write
import io.bouckaert.kdav.xml.XmlWriter
import io.bouckaert.kdav.xml.dav
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.withCharset
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondOutputStream

private val xmlContentType = ContentType.Application.Xml.withCharset(Charsets.UTF_8)

/** Answers with a document whose root is the `DAV:` element [root]. */
internal suspend fun ApplicationCall.respondXml(status: HttpStatusCode, root: String, content: Write) =
    respondBytes(buildString { XmlWriter(this).document(root, content) }.toByteArray(), xmlContentType, status)

/** Answers with a `DAV:multistatus`, which is sent while [content] writes it. */
internal suspend fun ApplicationCall.respondMultiStatus(content: suspend XmlWriter.() -> Unit) =
    respondOutputStream(xmlContentType, HttpStatusCode.MultiStatus) {
        val writer = bufferedWriter()
        XmlWriter(writer).document("multistatus") { content() }
        writer.flush()
    }

internal suspend fun ApplicationCall.respondError(error: DavException) {
    if (error.condition == null) return respond(error.status)
    respondXml(error.status, "error") {
        error.methodCondition?.let { element(dav(it)) {} }
        element(dav(error.condition)) { error.details(this) }
    }
}
