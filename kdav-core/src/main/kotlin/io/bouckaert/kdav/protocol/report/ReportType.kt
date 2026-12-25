package io.bouckaert.kdav.protocol.report

import io.bouckaert.kdav.protocol.property.Described
import org.w3c.dom.Element
import javax.xml.namespace.QName

/** A kind of report. */
internal interface ReportType {
    /** The element that asks for this. */
    val name: QName

    /** Whether there is such a report on [resource]. */
    fun supports(resource: Described): Boolean = true

    /** What the [request], an element called [name], asks for. */
    fun parse(request: Element): Report
}
