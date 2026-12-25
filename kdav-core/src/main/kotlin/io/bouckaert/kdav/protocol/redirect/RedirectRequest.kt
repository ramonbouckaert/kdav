package io.bouckaert.kdav.protocol.redirect

import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.failure.forbidden
import io.bouckaert.kdav.protocol.http.parseXml
import io.bouckaert.kdav.uri.UriReference
import io.bouckaert.kdav.xml.child
import io.bouckaert.kdav.xml.childElements
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.qName
import org.w3c.dom.Element

/** The body of a MKREDIRECTREF or UPDATEREDIRECTREF (RFC 4437), whose root is the `DAV:` element [method]. */
internal class RedirectRequest(body: ByteArray, method: String) {
    private val root = parseXml(body, method)

    /** Null if the request does not say. */
    val target: String? = root.child(REF_TARGET)?.let { target(it) }

    /** Null if the request does not say. */
    val isPermanent: Boolean? = root.child(REDIRECT_LIFETIME)?.let { isPermanent(it) }

    private fun target(element: Element): String {
        val href = element.childElements.singleOrNull { it.qName == dav("href") } ?: badRequest()
        return UriReference.parse(href.textContent.trim())?.toString() ?: forbidden("legal-reftarget")
    }

    private fun isPermanent(element: Element): Boolean {
        val lifetimes = element.childElements.map { it.qName }
        val known = lifetimes.filter { it == PERMANENT || it == TEMPORARY }
        if (lifetimes.isEmpty() || known.size > 1) badRequest()
        if (known.isEmpty()) forbidden("redirect-lifetime-supported")
        return known.single() == PERMANENT
    }
}
