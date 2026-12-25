package io.bouckaert.kdav.protocol.access.acl

import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.xml.child
import io.bouckaert.kdav.xml.childElements
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.qName
import org.w3c.dom.Element
import javax.xml.namespace.QName

/** An ACE as it is in the body of an ACL request, which kdav may not be able to store. */
internal class RequestedAce(element: Element) {
    private val whom = element.childElements.singleOf("principal", "invert")
    private val what = element.childElements.singleOf("grant", "deny")
    val isInverted = whom.qName == dav("invert")
    val isGrant = what.qName == dav("grant")

    /** Whether it claims to be an ACE that a request cannot change. */
    val isMarked = element.child(dav("protected")) != null || element.child(dav("inherited")) != null
    val principal: Element? = if (isInverted) null else whom.childElements.singleOf(*PRINCIPALS)

    /** The property that identifies the principal, if that is how it is identified. */
    val property: Element? = principal?.takeIf { it.qName == dav("property") }
        ?.let { it.childElements.singleOrNull() ?: badRequest() }
    val privileges: List<QName> = what.childElements.filter { it.qName == dav("privilege") }
        .flatMap { it.childElements.ifEmpty { badRequest() } }
        .map { it.qName }
        .ifEmpty { badRequest() }

    private companion object {
        val PRINCIPALS = arrayOf("href", "all", "authenticated", "unauthenticated", "property", "self")

        /** The only one of the `DAV:` elements called [names], ignoring any others (RFC 4918 section 17). */
        fun List<Element>.singleOf(vararg names: String): Element =
            filter { element -> names.any { dav(it) == element.qName } }.singleOrNull() ?: badRequest()
    }
}
