package io.bouckaert.kdav.protocol.report

import io.bouckaert.kdav.protocol.answer.AnswerStyle
import io.bouckaert.kdav.protocol.answer.answer
import io.bouckaert.kdav.protocol.answer.respondAnswers
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.property.missing
import io.bouckaert.kdav.protocol.resource.Resources
import io.bouckaert.kdav.protocol.response.propstat
import io.bouckaert.kdav.protocol.response.response
import io.bouckaert.kdav.protocol.response.status
import io.bouckaert.kdav.xml.DAV_NAMESPACE
import io.bouckaert.kdav.xml.Write
import io.bouckaert.kdav.xml.XmlWriter
import io.bouckaert.kdav.xml.childElements
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.davElement
import io.bouckaert.kdav.xml.qName
import io.bouckaert.kdav.xml.toElement
import io.ktor.http.HttpStatusCode
import org.w3c.dom.DOMException
import org.w3c.dom.Element
import java.util.IdentityHashMap
import javax.xml.XMLConstants.XMLNS_ATTRIBUTE_NS_URI
import javax.xml.namespace.QName

/** RFC 3253 section 3.8. */
internal class ExpandPropertyReport private constructor(private val properties: List<ExpandedProperty>) : Report {
    override val canHaveDepth: Boolean get() = true

    override suspend fun Exchange.answer(resource: Described, depth: Int) {
        val members = resources.membersWithin(resource, depth)
        respondAnswers { style ->
            val expansion = Expansion(resources, style)
            expansion.write(this, resource, properties)
            resources.walk(members, recurse = depth > 1) { expansion.write(this, it, properties) }
        }
    }

    /** A property to report. If it has [properties], those of whatever its URLs lead to replace the URLs. */
    private class ExpandedProperty(val name: QName, val properties: List<ExpandedProperty>) {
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

    /** Replaces URLs in properties with the properties of what they lead to. */
    private class Expansion(private val resources: Resources, private val style: AnswerStyle) {
        /** How much more can be written to expand properties. A small request could ask for a huge response. */
        private var room = MAX_EXPANSION

        /** Writes the response for [resource] to [out]. */
        suspend fun write(out: XmlWriter, resource: Described, properties: List<ExpandedProperty>) =
            out.answer(resource, style) { expand(resource, properties) }

        private suspend fun XmlWriter.expand(resource: Described, wanted: List<ExpandedProperty>) {
            val found = wanted.mapNotNull { property ->
                resource.property(property.name)?.let { property.name to expanded(resource, it, property.properties) }
            }.toMap()
            val missing = if (style.omitsMissing) emptyList() else wanted.map { it.name } - found.keys
            if (found.isNotEmpty() || missing.isEmpty()) propstat(HttpStatusCode.OK) { found.values.forEach { it() } }
            missing(missing)
        }

        /**
         * What [property] writes, with every URL replaced by a response that has the [properties] of what it leads to.
         */
        private suspend fun expanded(resource: Described, property: Write, properties: List<ExpandedProperty>): Write {
            if (properties.isEmpty()) return property
            val element = property.toElement()
            val responses = IdentityHashMap<Element, String>()
            for (href in element.hrefs()) responses[href] = nested(resource, href.textContent, properties)
            return { copy(element) { responses[it] } }
        }

        private suspend fun nested(from: Described, url: String, properties: List<ExpandedProperty>): String {
            val text = buildString {
                val writer = XmlWriter(this)
                val problem = try {
                    val target = if (room > 0) from.urls.resolveIfValid(url.trim()) else null
                    val resource = target?.let { resources.find(it.path) }
                    if (resource != null) write(writer, resource, properties)
                    when {
                        resource != null -> null
                        room > 0 -> HttpStatusCode.NotFound
                        else -> HttpStatusCode.InsufficientStorage
                    }
                } catch (e: DavException) {
                    e.status
                }
                if (problem != null) writer.response(url.trim()) { status(problem) }
            }
            room -= text.length
            return text
        }

        private companion object {
            const val MAX_EXPANSION = 8 * 1024 * 1024
        }
    }

    companion object : ReportType {
        override val name = dav("expand-property")

        override fun parse(request: Element) = ExpandPropertyReport(ExpandedProperty.allIn(request))
    }
}
