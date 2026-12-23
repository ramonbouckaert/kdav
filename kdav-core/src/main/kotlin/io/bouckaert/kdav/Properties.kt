package io.bouckaert.kdav

import io.bouckaert.kdav.storage.Resource
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.defaultForFilePath
import io.ktor.http.toHttpDate
import io.ktor.util.date.GMTDate
import org.w3c.dom.Element
import java.time.temporal.ChronoUnit
import javax.xml.namespace.QName
import javax.xml.stream.XMLStreamWriter

internal class NamedResource(val name: String, val resource: Resource)

/** The media type sent by GET, which `getcontenttype` must agree with. */
internal val NamedResource.contentType: ContentType
    get() = resource.contentType?.let { runCatching { ContentType.parse(it) }.getOrNull() }
        ?: ContentType.defaultForFilePath(name)

internal val Resource.lastModified: String get() = GMTDate(modified.toEpochMilli()).toHttpDate()

private typealias PropertyValue = XMLStreamWriter.() -> Unit

/** Returns null where the property is not defined on the resource. */
private val liveProperties: Map<QName, (NamedResource) -> PropertyValue?> = mapOf(
    dav("resourcetype") to { { if (it.resource.isCollection) element(dav("collection")) } },
    dav("creationdate") to { text(it.resource.created.truncatedTo(ChronoUnit.SECONDS).toString()) },
    dav("getlastmodified") to { text(it.resource.lastModified) },
    dav("getetag") to { text(it.resource.etag) },
    dav("getcontentlength") to { text(if (it.resource.isCollection) null else it.resource.length.toString()) },
    dav("getcontenttype") to { text(if (it.resource.isCollection) null else it.contentType.toString()) },
    dav("getcontentlanguage") to { text(it.resource.contentLanguage) },
)

private fun text(value: String?): PropertyValue? = value?.let { { writeCharacters(it) } }

/** What a PROPFIND asks for. */
internal sealed interface PropertyRequest {
    /** Properties asked for by name, which are reported as missing if they are not defined. */
    val named: Set<QName>

    data object Names : PropertyRequest {
        override val named: Set<QName> get() = emptySet()
    }

    data class All(override val named: Set<QName>) : PropertyRequest

    data class Only(override val named: Set<QName>) : PropertyRequest
}

internal fun parsePropfind(body: ByteArray): PropertyRequest {
    if (body.isEmpty()) return PropertyRequest.All(emptySet())
    val root = parseXml(body)
    if (root.qName != dav("propfind")) throw DavException(HttpStatusCode.BadRequest)
    val prop = root.child(dav("prop"))
    val requests = listOfNotNull(
        prop?.let { PropertyRequest.Only(it.propertyNames()) },
        root.child(dav("propname"))?.let { PropertyRequest.Names },
        root.child(dav("allprop"))?.let {
            PropertyRequest.All(root.child(dav("include"))?.propertyNames().orEmpty())
        },
    )
    return requests.singleOrNull() ?: throw DavException(HttpStatusCode.BadRequest)
}

private fun Element.propertyNames(): Set<QName> = childElements.mapTo(LinkedHashSet()) { it.qName }

/** Writes the `DAV:propstat` elements answering [request] for one resource. */
internal fun XMLStreamWriter.properties(request: PropertyRequest, target: NamedResource) {
    val wanted = if (request is PropertyRequest.Only) request.named else liveProperties.keys + request.named
    val values = wanted.associateWith { name -> liveProperties[name]?.invoke(target) }
    val found = values.filterValues { it != null }
    val missing = values.keys.filter { values[it] == null && it in request.named }

    if (found.isNotEmpty() || missing.isEmpty()) {
        propstat(HttpStatusCode.OK) {
            for ((name, value) in found) element(name) { if (request != PropertyRequest.Names) value!!() }
        }
    }
    if (missing.isNotEmpty()) propstat(HttpStatusCode.NotFound) { missing.forEach { element(it) } }
}

private inline fun XMLStreamWriter.propstat(status: HttpStatusCode, properties: XMLStreamWriter.() -> Unit) =
    element(dav("propstat")) {
        element(dav("prop")) { properties() }
        status(status)
    }
