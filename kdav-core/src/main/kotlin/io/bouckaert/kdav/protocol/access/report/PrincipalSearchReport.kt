package io.bouckaert.kdav.protocol.access.report

import io.bouckaert.kdav.protocol.access.principal.Principals
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.http.required
import io.bouckaert.kdav.protocol.property.DISPLAY_NAME
import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.property.propertyNames
import io.bouckaert.kdav.protocol.report.Report
import io.bouckaert.kdav.protocol.report.ReportType
import io.bouckaert.kdav.xml.child
import io.bouckaert.kdav.xml.childElements
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.qName
import org.w3c.dom.Element
import javax.xml.namespace.QName

/**
 * Principals with some text in their name (RFC 3744 section 9.4). It must contain all of [texts], or if that is null
 * nothing can match.
 */
internal class PrincipalSearchReport(
    private val texts: List<String>?,
    private val isEverywhere: Boolean,
    private val properties: Set<QName>?,
) : Report {
    override suspend fun Exchange.answer(resource: Described, depth: Int) {
        val collections = if (isEverywhere) listOf(Principals.USERS, Principals.GROUPS) else listOf(resource.path)
        val found = if (texts == null) emptyList() else collections.flatMap { principals.members(it) }.filter {
            val name = principals.name(it)
            texts.all { text -> name.contains(text, ignoreCase = true) }
        }
        respondPrincipals(found, properties)
    }

    companion object : ReportType {
        override val name = dav("principal-property-search")

        override fun parse(request: Element): PrincipalSearchReport {
            val properties = request.child(dav("prop"))?.propertyNames()
            val isEverywhere = request.child(dav("apply-to-principal-collection-set")) != null
            return PrincipalSearchReport(texts(request), isEverywhere, properties)
        }

        /** Null if a property is to be searched that cannot be. */
        private fun texts(request: Element): List<String>? {
            val searches = request.childElements.filter { it.qName == dav("property-search") }
                .ifEmpty { badRequest() }
                .map {
                    val names = it.child(dav("prop"))?.propertyNames().orEmpty().ifEmpty { badRequest() }
                    names to it.required("match").textContent
                }
            return if (searches.all { (names, _) -> names == setOf(DISPLAY_NAME) }) searches.map { it.second } else null
        }
    }
}
