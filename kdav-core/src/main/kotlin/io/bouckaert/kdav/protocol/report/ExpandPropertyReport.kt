package io.bouckaert.kdav.protocol.report

import io.bouckaert.kdav.protocol.answer.respondAnswers
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.xml.dav
import org.w3c.dom.Element

/** RFC 3253 section 3.8. */
internal class ExpandPropertyReport(private val properties: List<ExpandedProperty>) : Report {
    override val canHaveDepth: Boolean get() = true

    override suspend fun Exchange.answer(resource: Described, depth: Int) {
        val members = if (depth > 0 && resource.isCollection) resources.members(resource) else emptyList()
        respondAnswers { style ->
            val expansion = Expansion(resources, style)
            expansion.write(this, resource, properties)
            resources.walk(members, recurse = depth > 1) { expansion.write(this, it, properties) }
        }
    }

    companion object : ReportType {
        override val name = dav("expand-property")

        override fun parse(request: Element) = ExpandPropertyReport(ExpandedProperty.allIn(request))
    }
}
