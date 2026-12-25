package io.bouckaert.kdav.protocol.report

import io.bouckaert.kdav.protocol.failure.forbidden
import io.bouckaert.kdav.protocol.http.parseXml
import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.property.LiveProperty
import io.bouckaert.kdav.protocol.property.StructuredProperty
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.qName

/** Every kind of report that kdav has. */
internal class Reports(private val types: List<ReportType>) {
    /** RFC 3253 section 3.1.5. */
    val supported: LiveProperty<Described> = StructuredProperty(dav("supported-report-set")) {
        {
            for (type in types) if (type.supports(it)) {
                element(dav("supported-report")) { element(dav("report")) { element(type.name) } }
            }
        }
    }

    /** The report on [resource] that is in the [body] of a request. */
    fun parse(body: ByteArray, resource: Described): Report {
        val request = parseXml(body)
        val type = types.find { it.name == request.qName && it.supports(resource) } ?: forbidden("supported-report")
        return type.parse(request)
    }
}
