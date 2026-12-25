package io.bouckaert.kdav.protocol.report

import io.bouckaert.kdav.protocol.answer.AnswerStyle
import io.bouckaert.kdav.protocol.answer.answer
import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.property.missing
import io.bouckaert.kdav.protocol.resource.Resources
import io.bouckaert.kdav.protocol.response.propstat
import io.bouckaert.kdav.protocol.response.response
import io.bouckaert.kdav.protocol.response.status
import io.bouckaert.kdav.xml.Write
import io.bouckaert.kdav.xml.XmlWriter
import io.bouckaert.kdav.xml.toElement
import io.ktor.http.HttpStatusCode
import org.w3c.dom.Element
import java.util.IdentityHashMap

/** Replaces URLs in properties with the properties of what they lead to. */
internal class Expansion(private val resources: Resources, private val style: AnswerStyle) {
    /** How much more can be written to expand properties. Otherwise a small request could ask for a huge response. */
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

    /** What [property] writes, with every URL replaced by a response that has the [properties] of what it leads to. */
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
