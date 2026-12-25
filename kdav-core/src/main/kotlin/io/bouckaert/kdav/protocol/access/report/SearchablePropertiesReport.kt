package io.bouckaert.kdav.protocol.access.report

import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.property.DISPLAY_NAME
import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.report.Report
import io.bouckaert.kdav.protocol.report.ReportType
import io.bouckaert.kdav.protocol.response.respondXml
import io.bouckaert.kdav.xml.dav
import io.ktor.http.HttpStatusCode
import org.w3c.dom.Element

/** What a [PrincipalSearchReport] can look for (RFC 3744 section 9.5). */
internal object SearchablePropertiesReport : Report, ReportType {
    override val name = dav("principal-search-property-set")

    override fun parse(request: Element) = this

    override suspend fun Exchange.answer(resource: Described, depth: Int) =
        call.respondXml(HttpStatusCode.OK, name.localPart) {
            element(dav("principal-search-property")) {
                element(dav("prop")) { element(DISPLAY_NAME) }
                element(dav("description"), "Name of the Linux user or group", mapOf("xml:lang" to "en"))
            }
        }
}
