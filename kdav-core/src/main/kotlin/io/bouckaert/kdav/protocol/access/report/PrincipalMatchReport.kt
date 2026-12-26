package io.bouckaert.kdav.protocol.access.report

import io.bouckaert.kdav.protocol.access.principal.Principals
import io.bouckaert.kdav.protocol.answer.answer
import io.bouckaert.kdav.protocol.answer.respondAnswers
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.property.propertyNames
import io.bouckaert.kdav.protocol.property.requestedProperties
import io.bouckaert.kdav.protocol.report.Report
import io.bouckaert.kdav.protocol.report.ReportType
import io.bouckaert.kdav.protocol.report.hrefs
import io.bouckaert.kdav.xml.child
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.toElement
import org.w3c.dom.Element
import javax.xml.namespace.QName

/**
 * What is about the current user (RFC 3744 section 9.3). If there is a [property], it leads to the principal that has
 * to match.
 */
internal class PrincipalMatchReport(private val property: QName?, private val properties: Set<QName>?) : Report {
    override suspend fun Exchange.answer(resource: Described, depth: Int) {
        val members = resources.members(resource)
        respondAnswers { style ->
            resources.walk(members, recurse = true) { member ->
                if (member.isReadable && isCurrentUser(member)) write { answer(member, style, properties) }
            }
        }
    }

    /** Whether [resource] is a principal that matches the current user, or its [property] leads to one. */
    private fun Exchange.isCurrentUser(resource: Described): Boolean {
        val paths = if (property == null) {
            listOf(resource.path)
        } else {
            val hrefs = resource.property(property)?.toElement()?.hrefs().orEmpty()
            hrefs.mapNotNull { urls.resolveIfValid(it.textContent.trim())?.path }
        }
        return paths.any { path -> Principals.at(path)?.let { principals.isCurrent(it) } == true }
    }

    companion object : ReportType {
        override val name = dav("principal-match")

        override fun supports(resource: Described) = resource.isCollection

        override fun parse(request: Element): PrincipalMatchReport {
            val property = request.child(dav("principal-property"))
            if ((property == null) == (request.child(dav("self")) == null)) badRequest()
            return PrincipalMatchReport(
                property?.run { propertyNames().singleOrNull() ?: badRequest() },
                request.requestedProperties(),
            )
        }
    }
}
