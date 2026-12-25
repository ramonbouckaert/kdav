package io.bouckaert.kdav.protocol.report

import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.xml.DAV_NAMESPACE
import io.bouckaert.kdav.xml.childElements
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.davElement
import io.bouckaert.kdav.xml.qName
import org.w3c.dom.DOMException
import org.w3c.dom.Element
import javax.xml.XMLConstants.XMLNS_ATTRIBUTE_NS_URI
import javax.xml.namespace.QName

/** A property to report. If it has [properties], those of whatever its URLs lead to replace the URLs. */
internal class ExpandedProperty(val name: QName, val properties: List<ExpandedProperty>) {
    companion object {
        /** The ones that are asked for directly in the [parent]. */
        fun allIn(parent: Element): List<ExpandedProperty> =
            parent.childElements.filter { it.qName == dav("property") }.map {
                val name = it.getAttribute("name").ifEmpty { badRequest() }
                val namespace = if (it.hasAttribute("namespace")) it.getAttribute("namespace") else DAV_NAMESPACE
                // The response repeats these. No element can be in that namespace.
                if (!isXmlName(name) || namespace == XMLNS_ATTRIBUTE_NS_URI) badRequest()
                ExpandedProperty(QName(namespace, name), allIn(it))
            }.distinctBy { it.name }

        private fun isXmlName(name: String) = ':' !in name && try {
            davElement(dav(name), "")
            true
        } catch (_: DOMException) {
            false
        }
    }
}
