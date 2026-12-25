package io.bouckaert.kdav.protocol.response

import io.bouckaert.kdav.xml.XmlWriter
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.href
import io.ktor.http.HttpStatusCode

internal fun XmlWriter.status(status: HttpStatusCode) =
    element(dav("status"), "HTTP/1.1 ${status.value} ${status.description}")

internal inline fun XmlWriter.response(href: String, content: XmlWriter.() -> Unit) = element(dav("response")) {
    href(href)
    content()
}

internal inline fun XmlWriter.propstat(
    status: HttpStatusCode,
    condition: String? = null,
    description: String? = null,
    properties: XmlWriter.() -> Unit,
) = element(dav("propstat")) {
    element(dav("prop")) { properties() }
    status(status)
    if (condition != null) element(dav("error")) { element(dav(condition)) }
    if (description != null) element(dav("responsedescription"), description)
}
