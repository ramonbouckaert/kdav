package io.bouckaert.kdav.protocol.version

import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.http.optionalElement
import io.bouckaert.kdav.protocol.http.required
import io.bouckaert.kdav.protocol.property.propertyNames
import io.bouckaert.kdav.xml.child
import io.bouckaert.kdav.xml.dav
import javax.xml.namespace.QName

/** The body of an UPDATE (RFC 3253 section 7.1). */
internal class UpdateRequest(body: ByteArray) {
    private val root = optionalElement(body, "update") ?: badRequest()

    /** The URL of the version to go back to. */
    val version: String = root.required("version").required("href").textContent.trim()

    /** What to report about the file afterwards. */
    val properties: Set<QName>? = root.child(dav("prop"))?.propertyNames()
}
