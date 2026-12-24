package io.bouckaert.kdav

import io.ktor.http.ContentType

internal val mountContentType = ContentType("application", "davmount+xml")

/**
 * A document that has the user's WebDAV client open the collection at [url], an absolute URL (RFC 4709 section 3).
 * They are logged in as [username], if at all.
 */
internal fun mountDocument(url: String, username: String?): String = buildString {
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
