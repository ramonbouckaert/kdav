package io.bouckaert.kdav.protocol.content

import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.property.file.OC_MTIME
import io.bouckaert.kdav.protocol.property.file.fileTime
import io.bouckaert.kdav.protocol.property.file.isKeptBy
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.xml.CONTENT_LANGUAGE
import io.bouckaert.kdav.xml.davElement
import io.bouckaert.kdav.xml.isContentLanguage
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.contentLength
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.utils.io.copyTo
import org.w3c.dom.Element
import java.nio.channels.WritableByteChannel
import java.time.Instant
import javax.xml.namespace.QName

/** The file in the body of a request, and what the headers say about it. */
internal class Upload(private val call: ApplicationCall) {
    val contentType: String? = call.request.headers[HttpHeaders.ContentType]
    val properties: Map<QName, Element>

    /** When the file was last changed, or null if the client does not say. */
    val modified: Instant? get() = call.request.headers.fileTime

    init {
        // Storing a fragment as if it were the whole would corrupt the resource (RFC 9110 section 14.5).
        if (HttpHeaders.ContentRange in call.request.headers) badRequest()
        if (contentType?.let { runCatching { ContentType.parse(it) } }?.isFailure == true) badRequest()
        val language = call.request.headers[HttpHeaders.ContentLanguage]
        if (language != null && !isContentLanguage(language)) badRequest()
        properties = listOfNotNull(language).associate { CONTENT_LANGUAGE to davElement(CONTENT_LANGUAGE, it) }
    }

    suspend fun receive(sink: WritableByteChannel) {
        val received = call.receiveChannel().copyTo(sink)
        val expected = call.request.contentLength()
        if (expected != null && received != expected) badRequest()
    }

    /** Tells a client that asked for it that the [resource] it has uploaded kept its modification time. */
    fun confirmTime(resource: Resource) {
        if (call.request.headers.isKeptBy(resource)) call.response.header(OC_MTIME, "accepted")
    }
}
