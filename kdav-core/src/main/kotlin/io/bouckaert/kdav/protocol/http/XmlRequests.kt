package io.bouckaert.kdav.protocol.http

import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.failure.forbidden
import io.bouckaert.kdav.xml.Detacher
import io.bouckaert.kdav.xml.child
import io.bouckaert.kdav.xml.childElements
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.parseDocument
import io.bouckaert.kdav.xml.qName
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import org.w3c.dom.Element
import org.xml.sax.SAXException
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.channels.Channels

internal const val MAX_XML_BODY = 1024 * 1024L

/**
 * A `DOCTYPE` or `ENTITY` declaration with an external identifier. This runs only after the parser has already
 * rejected the body, to tell that case apart. The gap between the keyword and `SYSTEM`/`PUBLIC` is bounded, because
 * an external identifier always follows within a few characters, and an unbounded `[^>\[]*` before a part that is
 * not there makes matching take time that grows with the square of the length of a crafted body.
 */
private val externalEntity = Regex("""<!(DOCTYPE|ENTITY)\s[^>\[]{0,256}?\s(SYSTEM|PUBLIC)\s""")

/** Whether the body is declared to be XML. One that is not declared to be anything gets the benefit of the doubt. */
internal val ApplicationCall.hasXmlBody: Boolean
    get() {
        val header = request.headers[HttpHeaders.ContentType] ?: return true
        val type = parseContentType(header) ?: return false
        return type.match(ContentType.Application.Xml) || type.match(ContentType.Text.Xml) ||
            type.contentSubtype.endsWith("+xml", ignoreCase = true)
    }

internal suspend fun ApplicationCall.receiveXml(): ByteArray {
    val body = object : ByteArrayOutputStream() {
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            if (size() + length > MAX_XML_BODY) throw DavException(HttpStatusCode.PayloadTooLarge)
            super.write(bytes, offset, length)
        }
    }
    receiveBody(Channels.newChannel(body))
    return body.toByteArray()
}

/** Parses a request body. */
internal fun parseXml(body: ByteArray): Element = try {
    parseDocument(body)
} catch (_: SAXException) {
    if (externalEntity.containsMatchIn(body.decodeToString())) forbidden("no-external-entities")
    badRequest()
} catch (_: IOException) { // invalid character encoding
    badRequest()
}

/** Parses a request body that must be the `DAV:` element called [name]. */
internal fun parseXml(body: ByteArray, name: String): Element =
    parseXml(body).also { if (it.qName != dav(name)) badRequest() }

/** The first `DAV:` element called [name] in this one. A request without it makes no sense. */
internal fun Element.required(name: String): Element = child(dav(name)) ?: badRequest()

/** The only child that is one of the `DAV:` elements called [names], ignoring any others (RFC 4918 section 17). */
internal fun Element.only(vararg names: String): Element =
    childElements.singleOrNull { child -> names.any { dav(it) == child.qName } } ?: badRequest()

/** The most results that this element wants, which it has in a `DAV:limit`. Without one, there is no limit. */
internal fun Element.resultLimit(): Int = child(dav("limit"))?.required("nresults")?.count() ?: Int.MAX_VALUE

/** The number in this element. One that is too big becomes the highest, because there cannot be so many of anything. */
private fun Element.count(): Int {
    val text = textContent.trim()
    if (text.isEmpty() || text.any { it !in '0'..'9' }) badRequest()
    return text.toIntOrNull() ?: Int.MAX_VALUE
}

/**
 * A copy of [element], which is in the body of a request, that means the same outside it. Fails if all the copies from
 * one request together would have more added to them than a request can hold.
 */
internal fun Detacher.detachFromRequest(element: Element): Element =
    detach(element) ?: throw DavException(HttpStatusCode.InsufficientStorage)
