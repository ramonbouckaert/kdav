package io.bouckaert.kdav.protocol.version

import io.bouckaert.kdav.protocol.answer.answer
import io.bouckaert.kdav.protocol.answer.respondAnswers
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.property.propertyNames
import io.bouckaert.kdav.protocol.report.Report
import io.bouckaert.kdav.protocol.report.ReportType
import io.bouckaert.kdav.protocol.resource.LocatedResource
import io.bouckaert.kdav.xml.child
import io.bouckaert.kdav.xml.dav
import org.w3c.dom.Element
import javax.xml.namespace.QName

/** Every version of a file (RFC 3253 section 3.7). */
internal class VersionTreeReport(private val properties: Set<QName>?) : Report {
    /** A file has no members that it could make a difference for. */
    override val canHaveDepth: Boolean get() = true

    override suspend fun Exchange.answer(resource: Described, depth: Int) {
        val versions = resources.versions(resource as LocatedResource)
        respondAnswers { style -> for (version in versions) answer(version, style, properties) }
    }

    companion object : ReportType {
        override val name = dav("version-tree")

        override fun supports(resource: Described) =
            resource is LocatedResource && (resource.version ?: resource.resource.versions) != null

        override fun parse(request: Element) = VersionTreeReport(request.child(dav("prop"))?.propertyNames())
    }
}
