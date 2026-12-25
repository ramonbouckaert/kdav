package io.bouckaert.kdav

import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.defaultForFilePath
import io.ktor.http.toHttpDate
import io.ktor.util.date.GMTDate
import org.w3c.dom.Element
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.xml.namespace.QName

/** A resource at [path], the request [target] that URLs in its properties are based on, and who is asking. */
internal class LocatedResource(
    val target: Target,
    val path: ResourcePath,
    val resource: Resource,
    val user: Principal?,
)

internal val CONTENT_LANGUAGE = dav("getcontentlanguage")
internal val RESOURCE_TYPE = dav("resourcetype")
private val DISPLAY_NAME = dav("displayname")
private val CURRENT_USER = dav("current-user-principal")
private val RESOURCE_ID = dav("resource-id")
private val SUPPORTED_LIVE_PROPERTIES = dav("supported-live-property-set")
private val SUPPORTED_METHODS = dav("supported-method-set")

/** The media type sent by GET, which `getcontenttype` must agree with. */
internal fun Resource.contentTypeAt(path: ResourcePath): ContentType =
    contentType?.let { runCatching { ContentType.parse(it) }.getOrNull() }
        ?: ContentType.defaultForFilePath(path.segments.lastOrNull().orEmpty())

internal val Resource.contentLanguage: String? get() = properties[CONTENT_LANGUAGE]?.textContent?.trim()

internal val Resource.lastModified: String get() = GMTDate(modified.toEpochMilli()).toHttpDate()

/** Whether GET can have anything to send. */
private val Resource.hasContent: Boolean get() = !isCollection && redirect == null

private fun XmlWriter.resourceType(resource: Resource) {
    if (resource.isCollection) element(dav("collection"))
    if (resource.redirect != null) element(dav("redirectref"))
}

private typealias Write = XmlWriter.() -> Unit

/** Properties whose content the server works out. The result is null where one is not defined on the resource. */
private val computedProperties: Map<QName, (LocatedResource) -> Write?> = mapOf(
    RESOURCE_TYPE to { { resourceType(it.resource) } },
    dav("creationdate") to { content(it.resource.created.truncatedTo(ChronoUnit.SECONDS).toString()) },
    dav("getlastmodified") to { content(it.resource.lastModified) },
    dav("getetag") to { content(it.resource.etag) },
    dav("getcontentlength") to { content(if (it.resource.hasContent) it.resource.length.toString() else null) },
    dav("getcontenttype") to {
        content(if (it.resource.hasContent) it.resource.contentTypeAt(it.path).toString() else null)
    },
    dav("lockdiscovery") to { { activeLocks(it.resource.locks, it.target) } },
    dav("supportedlock") to { { supportedLocks() } },
    dav("quota-available-bytes") to { content(it.resource.quota?.available?.toString()) },
    dav("quota-used-bytes") to { content(it.resource.quota?.used?.toString()) },
    dav("add-member") to { if (it.resource.isCollection) addMember(it) else null },
    CURRENT_USER to { { currentUser(it.user, it.target) } },
    RESOURCE_ID to { it.resource.id?.let { id -> resourceId(id) } },
    REF_TARGET to { it.resource.redirect?.let { redirect -> { element(dav("href"), redirect.target) } } },
    REDIRECT_LIFETIME to { it.resource.redirect?.let { redirect -> { lifetime(redirect) } } },
    ORDERING_TYPE to { if (it.resource.isCollection) orderingType(it.resource) else null },
    SUPPORTED_LIVE_PROPERTIES to { { supportedLiveProperties(it) } },
    SUPPORTED_METHODS to { { supportedMethods(it.resource.methods) } },
)

/**
 * Left out of `allprop`, as RFC 4331 section 2, RFC 5995 section 3.2.1, RFC 5842 section 3, RFC 4437 section 13, RFC
 * 3648 section 4.1 and RFC 3253 section 3.11 ask. RFC 5397 does not say, but its property tells a client nothing that
 * depends on the resource.
 */
private val propertiesNotInAll = setOf(
    dav("quota-available-bytes"),
    dav("quota-used-bytes"),
    dav("add-member"),
    CURRENT_USER,
    RESOURCE_ID,
    REF_TARGET,
    REDIRECT_LIFETIME,
    ORDERING_TYPE,
    SUPPORTED_LIVE_PROPERTIES,
    SUPPORTED_METHODS,
)

/** Properties that clients cannot change. */
internal val protectedProperties: Set<QName> = computedProperties.keys

/** The URL to POST new members to, which is the collection's own (RFC 5995 section 3.2.1). */
private fun addMember(collection: LocatedResource): Write =
    { element(dav("href"), collection.target.href(collection.path, true)) }

/** RFC 5842 section 3.1. */
private fun resourceId(id: UUID): Write = { element(dav("href"), "urn:uuid:$id") }

/** RFC 3648 section 4.1.1. */
private fun orderingType(collection: Resource): Write =
    { element(dav("href"), orderingTypeUri(collection.orderingType)) }

/** RFC 3253 section 3.1.3. */
private fun XmlWriter.supportedMethods(methods: List<HttpMethod>) {
    for (method in methods) raw("<D:supported-method name=\"${method.value}\"/>")
}

/** RFC 5397 section 3. */
private fun XmlWriter.currentUser(user: Principal?, target: Target) {
    if (user == null) element(dav("unauthenticated")) else href(user, target)
}

private fun XmlWriter.href(principal: Principal, target: Target) =
    element(dav("href"), target.href(principal.path, isCollection = false))

private fun XmlWriter.supportedLiveProperties(target: LocatedResource) {
    val names = computedProperties.filterValues { it(target) != null }.keys
    supportedLiveProperties(if (target.resource.hasContent) names + CONTENT_LANGUAGE else names)
}

/** RFC 3253 section 3.1.4. */
private fun XmlWriter.supportedLiveProperties(names: Set<QName>) {
    for (name in names) {
        element(dav("supported-live-property")) { element(dav("prop")) { element(name) } }
    }
}

/** The properties of a principal (RFC 3744 section 4), which are all protected. */
private fun principalProperties(
    principal: Principal,
    id: UUID?,
    user: Principal,
    target: Target,
): Map<QName, Write> = buildMap {
    put(RESOURCE_TYPE) { element(dav("principal")) }
    put(DISPLAY_NAME) { text(principal.name) }
    put(dav("principal-URL")) { href(principal, target) }
    put(dav("alternate-URI-set")) {}
    put(dav("group-membership")) { for (group in principal.groups) href(group, target) }
    put(CURRENT_USER) { currentUser(user, target) }
    if (id != null) put(RESOURCE_ID, resourceId(id))
    put(SUPPORTED_METHODS) { supportedMethods(principalMethods) }
    put(SUPPORTED_LIVE_PROPERTIES) { supportedLiveProperties(this@buildMap.keys) }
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
    val names = computedProperties.keys + target.resource.properties.keys
    properties(request, names, propertiesNotInAll, omitMissing) { property(it, target) }
}

/** Writes the `DAV:propstat` elements answering a [request] from [user] for [principal], which [id] identifies. */
internal fun XmlWriter.properties(
    request: PropertyRequest,
    principal: Principal,
    id: UUID?,
    user: Principal,
    target: Target,
    omitMissing: Boolean,
) {
    val properties = principalProperties(principal, id, user, target)
    // RFC 3744 section 4 asks for the rest to be left out of allprop.
    val notInAll = properties.keys - setOf(RESOURCE_TYPE, DISPLAY_NAME)
    properties(request, properties.keys, notInAll, omitMissing) { name ->
        properties[name]?.let { content -> { element(name) { content() } } }
    }
}

/** Writes the answer to [request] for a resource with properties called [names]. */
private fun XmlWriter.properties(
    request: PropertyRequest,
    names: Set<QName>,
    notInAll: Set<QName>,
    omitMissing: Boolean,
    property: (QName) -> Write?,
) {
    val wanted = when (request) {
        is PropertyRequest.Only -> request.named
        is PropertyRequest.All -> names - notInAll + request.named
        PropertyRequest.Names -> names
    }
    val found = wanted.mapNotNull { name -> property(name)?.let { name to it } }.toMap()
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
    return target.resource.properties[name]?.let { { copy(it.withoutObviousDatatype()) } }
}
