package io.bouckaert.kdav.protocol.listing

import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.http.respondHead
import io.bouckaert.kdav.xml.XmlWriter
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.httpMethod
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes

private val mountContentType = ContentType("application", "davmount+xml")

/** Sends a document that opens a collection in the user's WebDAV client (RFC 4709). */
internal suspend fun Exchange.sendMountDocument() {
    val url = urls.server + urls.href(target.path, isCollection = true)
    val document = mountDocument(url, user?.name).toByteArray()
    call.response.header(HttpHeaders.CacheControl, "private") // it is for this user (section 3.4)
    if (call.request.httpMethod == HttpMethod.Head) {
        call.respondHead(HttpStatusCode.OK, mountContentType, document.size.toLong())
    } else {
        call.respondBytes(document, mountContentType)
    }
}

/**
 * A document that has the user's WebDAV client open the collection at [url], an absolute URL (RFC 4709 section 3).
 * They are logged in as [username], if at all.
 */
private fun mountDocument(url: String, username: String?): String = buildString {
    val xml = XmlWriter(this)
    fun element(name: String, text: String) {
        xml.raw("<dm:$name>")
        xml.text(text)
        xml.raw("</dm:$name>")
    }
    xml.raw("""<?xml version="1.0" encoding="UTF-8"?><dm:mount xmlns:dm="http://purl.org/NET/webdav/mount">""")
    element("url", url)
    if (username != null) element("username", username)
    xml.raw("</dm:mount>")
}
