package io.bouckaert.kdav

import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.defaultForFilePath
import io.ktor.http.toHttpDate
import io.ktor.util.date.GMTDate
import org.w3c.dom.Element
import java.time.temporal.ChronoUnit
import javax.xml.namespace.QName

/** A resource at [path], and the request [target] that URLs in its properties are based on. */
internal class LocatedResource(val target: Target, val path: ResourcePath, val resource: Resource)

internal val CONTENT_LANGUAGE = dav("getcontentlanguage")
internal val RESOURCE_TYPE = dav("resourcetype")

/** The media type sent by GET, which `getcontenttype` must agree with. */
internal val LocatedResource.contentType: ContentType
    get() = resource.contentType?.let { runCatching { ContentType.parse(it) }.getOrNull() }
        ?: ContentType.defaultForFilePath(path.segments.lastOrNull().orEmpty())

internal val Resource.contentLanguage: String? get() = properties[CONTENT_LANGUAGE]?.textContent?.trim()

internal val Resource.lastModified: String get() = GMTDate(modified.toEpochMilli()).toHttpDate()

private typealias Write = XmlWriter.() -> Unit

/** Properties whose content the server works out. The result is null where one is not defined on the resource. */
private val computedProperties: Map<QName, (LocatedResource) -> Write?> = mapOf(
    RESOURCE_TYPE to { { if (it.resource.isCollection) element(dav("collection")) } },
    dav("creationdate") to { content(it.resource.created.truncatedTo(ChronoUnit.SECONDS).toString()) },
    dav("getlastmodified") to { content(it.resource.lastModified) },
    dav("getetag") to { content(it.resource.etag) },
    dav("getcontentlength") to { content(if (it.resource.isCollection) null else it.resource.length.toString()) },
    dav("getcontenttype") to { content(if (it.resource.isCollection) null else it.contentType.toString()) },
    dav("lockdiscovery") to { { activeLocks(it.resource.locks, it.target) } },
    dav("supportedlock") to { { supportedLocks() } },
    dav("quota-available-bytes") to { content(it.resource.quota?.available?.toString()) },
    dav("quota-used-bytes") to { content(it.resource.quota?.used?.toString()) },
    dav("add-member") to { if (it.resource.isCollection) addMember(it) else null },
    dav("supported-live-property-set") to { { supportedLiveProperties(it) } },
)

/** Left out of `allprop`, as RFC 4331 section 2, RFC 5995 section 3.2.1 and RFC 3253 section 3.11 ask. */
private val propertiesNotInAll = setOf(
    dav("quota-available-bytes"),
    dav("quota-used-bytes"),
    dav("add-member"),
    dav("supported-live-property-set"),
)

/** Properties that clients cannot change. */
internal val protectedProperties: Set<QName> = computedProperties.keys

/** The URL to POST new members to, which is the collection's own (RFC 5995 section 3.2.1). */
private fun addMember(collection: LocatedResource): Write =
    { element(dav("href"), collection.target.href(collection.path, true)) }

/** RFC 3253 section 3.1.4. */
private fun XmlWriter.supportedLiveProperties(target: LocatedResource) {
    val names = computedProperties.filterValues { it(target) != null }.keys
    for (name in if (target.resource.isCollection) names else names + CONTENT_LANGUAGE) {
        element(dav("supported-live-property")) { element(dav("prop")) { element(name) } }
    }
}

private fun content(value: String?): Write? = value?.let { { text(it) } }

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
internal fun XmlWriter.properties(request: PropertyRequest, target: LocatedResource, omitMissing: Boolean) {
    val wanted = when (request) {
        is PropertyRequest.Only -> request.named
        is PropertyRequest.All ->
            computedProperties.keys - propertiesNotInAll + target.resource.properties.keys + request.named
        PropertyRequest.Names -> computedProperties.keys + target.resource.properties.keys
    }
    val found = wanted.mapNotNull { name -> property(name, target)?.let { name to it } }.toMap()
    val missing = if (omitMissing) emptySet() else request.named - found.keys

    if (found.isNotEmpty() || missing.isEmpty()) {
        propstat(HttpStatusCode.OK) {
            for ((name, write) in found) if (request == PropertyRequest.Names) element(name) else write()
        }
    }
    if (missing.isNotEmpty()) propstat(HttpStatusCode.NotFound) { missing.forEach { element(it) } }
}

/** Writes the whole property element, or is null if the property is not defined. */
private fun property(name: QName, target: LocatedResource): Write? {
    val computed = computedProperties[name]
    if (computed != null) return computed(target)?.let { content -> { element(name) { content() } } }
    return target.resource.properties[name]?.let { { copy(it) } }
}
