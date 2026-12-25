package io.bouckaert.kdav

import io.bouckaert.kdav.storage.Grantee
import io.bouckaert.kdav.storage.Redirect
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.Version
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.defaultForFilePath
import io.ktor.http.toHttpDate
import io.ktor.util.date.GMTDate
import org.w3c.dom.Element
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.xml.namespace.QName

internal typealias Write = XmlWriter.() -> Unit

/** Something that has properties, as one user sees it: a resource in the store, or a principal. */
internal interface Described {
    /** The target of the request, which URLs in properties are based on. */
    val target: Target
    val path: ResourcePath
    val isCollection: Boolean

    /** Null unless this only sends clients somewhere else. */
    val redirect: Redirect?

    /** Whether the user may know more about this than its URL. */
    val isReadable: Boolean

    /** Every property that is defined on this. */
    val names: Set<QName>

    /** The ones that `allprop` leaves out. */
    val namesNotInAll: Set<QName>

    /** Writes the whole property element. Null if the property is not defined. */
    fun property(name: QName): Write?

    /** What a search can know about a property. Null if it is not defined, or the user may not read it. */
    fun value(name: QName): PropertyValue?
}

internal val Described.href: String get() = target.href(path, isCollection)

/** The [resource] at [path], which can be a [version] of a file. */
internal class LocatedResource(
    override val target: Target,
    override val path: ResourcePath,
    val resource: Resource,
    val user: User?,
    val version: Version? = null,
) : Described {
    /** The path of the file that this is, or that this is a version of. */
    val file: ResourcePath get() = VersionPath.parse(path)?.file ?: path
    val methods: List<HttpMethod> get() = if (version == null) resource.methods else versionMethods

    override val isCollection: Boolean get() = resource.isCollection
    override val redirect: Redirect? get() = resource.redirect
    override val isReadable: Boolean get() = user.has(Privilege.Read, resource)
    override val names: Set<QName> get() = computedProperties.keys + resource.properties.keys
    override val namesNotInAll: Set<QName> get() = propertiesNotInAll

    override fun property(name: QName): Write? {
        val computed = computedProperties[name]
        if (computed != null) return computed(this)?.let { content -> { element(name) { content() } } }
        return resource.properties[name]?.let { { copy(it.withoutObviousDatatype()) } }
    }

    override fun value(name: QName): PropertyValue? = when {
        !isReadable -> null
        name in textProperties -> textProperties.getValue(name).value(this)
        name == SYNC_TOKEN -> resource.sync?.let { PropertyValue(it.token) }
        name in computedProperties -> computedProperties.getValue(name)(this)?.let { PropertyValue(text = null) }
        else -> resource.properties[name]?.let { PropertyValue(it) }
    }
}

/** A principal, or a collection of them. */
internal class PrincipalResource(
    override val target: Target,
    override val path: ResourcePath,
    override val isCollection: Boolean,
    private val properties: Map<QName, Write>,
) : Described {
    override val redirect: Redirect? get() = null
    override val isReadable: Boolean get() = true
    override val names: Set<QName> get() = properties.keys

    /** RFC 3744 section 4 asks for all but these two to be left out. */
    override val namesNotInAll: Set<QName> get() = names - setOf(RESOURCE_TYPE, DISPLAY_NAME)

    override fun property(name: QName): Write? =
        properties[name]?.let { content -> { element(name) { content() } } }

    override fun value(name: QName): PropertyValue? = property(name)?.let { PropertyValue(it.toElement()) }
}

/** The element that this writes. */
internal fun Write.toElement(): Element {
    val document = buildString { XmlWriter(this).document("prop") { this@toElement() } }
    return parseDocument(document.toByteArray()).childElements.single()
}

internal val CONTENT_LANGUAGE = dav("getcontentlanguage")
internal val RESOURCE_TYPE = dav("resourcetype")
internal val DISPLAY_NAME = dav("displayname")
internal val OWNER = dav("owner")
internal val GROUP = dav("group")
private val CURRENT_USER = dav("current-user-principal")
private val RESOURCE_ID = dav("resource-id")
private val SUPPORTED_LIVE_PROPERTIES = dav("supported-live-property-set")
private val SUPPORTED_METHODS = dav("supported-method-set")
private val SUPPORTED_REPORTS = dav("supported-report-set")
private val SUPPORTED_GRAMMARS = dav("supported-query-grammar-set")
private val SUPPORTED_PRIVILEGES = dav("supported-privilege-set")
internal val SYNC_TOKEN = dav("sync-token")
private val CURRENT_PRIVILEGES = dav("current-user-privilege-set")
private val ACL = dav("acl")
private val ACL_RESTRICTIONS = dav("acl-restrictions")
private val INHERITED_ACLS = dav("inherited-acl-set")
private val PRINCIPAL_COLLECTIONS = dav("principal-collection-set")
private val CHECKED_IN = dav("checked-in")
private val CHECKED_OUT = dav("checked-out")
private val AUTO_VERSION = dav("auto-version")
private val PREDECESSORS = dav("predecessor-set")
private val SUCCESSORS = dav("successor-set")
private val CHECKOUTS = dav("checkout-set")
private val VERSION_NAME = dav("version-name")

/** The media type sent by GET, which `getcontenttype` must agree with. */
internal fun Resource.contentTypeAt(path: ResourcePath): ContentType =
    if (isCollection) {
        listingContentType
    } else {
        contentType?.let { runCatching { ContentType.parse(it) }.getOrNull() }
            ?: ContentType.defaultForFilePath(path.segments.lastOrNull().orEmpty())
    }

internal val Resource.contentLanguage: String? get() = properties[CONTENT_LANGUAGE]?.textContent?.trim()

/** Never in the future, whatever the file says (RFC 9110 section 8.8.2.1). */
internal val Resource.pastModified: Instant get() = minOf(modified, Instant.now())

internal val Resource.lastModified: String get() = GMTDate(pastModified.toEpochMilli()).toHttpDate()

/** Whether this is a file, and not a collection or a redirect. */
internal val Resource.hasContent: Boolean get() = !isCollection && redirect == null

private fun XmlWriter.resourceType(resource: Resource) {
    if (resource.isCollection) element(dav("collection"))
    if (resource.redirect != null) element(dav("redirectref"))
}

/** A property whose [text] the server works out. That is null where the property is not defined. */
private class TextProperty(
    val datatype: String,
    /** The value in the way that the [datatype] is written, if that is not how the property is. */
    val typedText: ((LocatedResource) -> String?)? = null,
    val text: (LocatedResource) -> String?,
) {
    fun value(resource: LocatedResource): PropertyValue? =
        text(resource)?.let { PropertyValue(it, datatype, if (typedText == null) it else typedText(resource)) }
}

private val textProperties: Map<QName, TextProperty> = mapOf(
    dav("creationdate") to TextProperty("dateTime") { it.resource.created.toSeconds() },
    dav("getlastmodified") to
        TextProperty("dateTime", typedText = { it.resource.pastModified.toSeconds() }) { it.resource.lastModified },
    dav("getetag") to TextProperty("string") { it.resource.etag },
    dav("getcontentlength") to
        TextProperty("nonNegativeInteger") { if (it.resource.hasContent) it.resource.length.toString() else null },
    dav("getcontenttype") to
        TextProperty("string") { it.resource.contentTypeAt(it.path).toString().takeIf { _ -> it.redirect == null } },
    dav("quota-available-bytes") to TextProperty("nonNegativeInteger") { it.resource.quota?.available?.toString() },
    dav("quota-used-bytes") to TextProperty("nonNegativeInteger") { it.resource.quota?.used?.toString() },
    VERSION_NAME to TextProperty("string") { it.version?.name },
    EXECUTABLE to TextProperty("string") { it.resource.isExecutable?.let { can -> if (can) "T" else "F" } },
)

private fun Instant.toSeconds() = truncatedTo(ChronoUnit.SECONDS).toString()

/** The properties whose types are known, by type. */
internal val searchableProperties: Map<String, List<QName>> =
    (textProperties.mapValues { it.value.datatype } + listOf(DISPLAY_NAME, CONTENT_LANGUAGE).associateWith { "string" })
        .entries.groupBy({ it.value }, { it.key })

/** Properties whose content the server works out. The result is null where one is not defined on the resource. */
private val computedProperties: Map<QName, (LocatedResource) -> Write?> = mapOf(
    RESOURCE_TYPE to { { resourceType(it.resource) } },
    *textProperties.map { (name, property) -> name to { it: LocatedResource -> content(property.text(it)) } }
        .toTypedArray(),
    dav("lockdiscovery") to { { activeLocks(it.resource.locks, it.target) } },
    dav("supportedlock") to { if (it.version == null) { { supportedLocks() } } else { {} } },
    dav("add-member") to { if (it.resource.isCollection) addMember(it) else null },
    CURRENT_USER to { { currentUser(it.user?.linuxUser?.let { user -> Grantee.User(user.id) }, it.target) } },
    RESOURCE_ID to { it.resource.id?.let { id -> resourceId(id) } },
    REF_TARGET to { it.resource.redirect?.let { redirect -> { element(dav("href"), redirect.target) } } },
    REDIRECT_LIFETIME to { it.resource.redirect?.let { redirect -> { lifetime(redirect) } } },
    ORDERING_TYPE to { if (it.resource.isCollection) orderingType(it.resource) else null },
    SUPPORTED_LIVE_PROPERTIES to { { supportedLiveProperties(it) } },
    SUPPORTED_METHODS to { { supportedMethods(it.methods) } },
    SUPPORTED_REPORTS to { { supportedReports(it) } },
    SUPPORTED_GRAMMARS to { if (SEARCH in it.methods) { { supportedGrammars() } } else null },
    OWNER to { it.resource.permissions?.let { has -> { href(Grantee.User(has.owner), it.target) } } },
    GROUP to { it.resource.permissions?.let { has -> { href(Grantee.Group(has.group), it.target) } } },
    SUPPORTED_PRIVILEGES to { { supportedPrivileges(isPrincipal = false) } },
    CURRENT_PRIVILEGES to { { currentPrivileges(it.user, it.resource) } },
    ACL to { it.resource.permissions?.let { has -> { acl(has, it.target) } } },
    ACL_RESTRICTIONS to { { element(dav("no-invert")) } },
    INHERITED_ACLS to { {} },
    PRINCIPAL_COLLECTIONS to { { principalCollections(it.target) } },
    SYNC_TOKEN to { it.resource.sync?.let { sync -> { text(sync.token) } } }, // which can make a snapshot
    CHECKED_IN to { it.checkedIn?.let { id -> versions(it, listOf(id)) } },
    CHECKED_OUT to { it.checkedOut?.let { id -> versions(it, listOf(id)) } },
    AUTO_VERSION to { it.resource.versions?.let { { element(dav("checkout")) } } },
    PREDECESSORS to {
        // For a file that is checked out, this is what the next version gets (section 3.3.2).
        if (it.version == null) it.checkedOut?.let { id -> versions(it, listOf(id)) }
        else versions(it, listOfNotNull(it.version.predecessor))
    },
    SUCCESSORS to { it.version?.let { version -> versions(it, version.successors) } },
    CHECKOUTS to { it.version?.let { version -> checkouts(it, version) } },
)

/** The version that this is, if this is a file that is checked in (RFC 3253 section 3.2.1). */
private val LocatedResource.checkedIn: String?
    get() = resource.versions?.takeIf { it.isCheckedIn }?.current?.id

/** The version that this was before it was changed, if this is a file that is checked out (RFC 3253 section 3.3.1). */
private val LocatedResource.checkedOut: String?
    get() = resource.versions?.takeUnless { it.isCheckedIn }?.current?.id

/** The URLs of the versions of a file that have these [ids]. */
private fun versions(resource: LocatedResource, ids: List<String>): Write = {
    for (id in ids) {
        element(dav("href"), resource.target.href(VersionPath(resource.file, id).path, isCollection = false))
    }
}

/** RFC 3253 section 3.4.3. */
private fun checkouts(resource: LocatedResource, version: Version): Write = {
    if (version.isCheckedOut) element(dav("href"), resource.target.href(resource.file, isCollection = false))
}

/**
 * Left out of `allprop`, as RFC 4331 section 2, RFC 5995 section 3.2.1, RFC 5842 section 3, RFC 4437 section 13, RFC
 * 3648 section 4.1, RFC 3253 section 3.11, RFC 3744 section 5 and RFC 6578 section 4 ask. RFC 5397 and RFC 5323 do
 * not say, but their properties tell a client nothing that depends on the resource. RFC 4918 section 9.1 lets a
 * server leave out any live property that it does not define itself, such as the last one here.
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
    SUPPORTED_REPORTS,
    SUPPORTED_GRAMMARS,
    OWNER,
    GROUP,
    SUPPORTED_PRIVILEGES,
    CURRENT_PRIVILEGES,
    ACL,
    ACL_RESTRICTIONS,
    INHERITED_ACLS,
    PRINCIPAL_COLLECTIONS,
    SYNC_TOKEN,
    CHECKED_IN,
    CHECKED_OUT,
    AUTO_VERSION,
    PREDECESSORS,
    SUCCESSORS,
    CHECKOUTS,
    VERSION_NAME,
    EXECUTABLE,
)

/** Properties that clients cannot change. */
internal val protectedProperties: Set<QName> = computedProperties.keys - EXECUTABLE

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

/** RFC 3253 section 3.1.5. */
private fun XmlWriter.supportedReports(resource: Described) {
    for (name in resource.reports) {
        element(dav("supported-report")) { element(dav("report")) { element(name) } }
    }
}

/** RFC 5397 section 3. */
private fun XmlWriter.currentUser(user: Grantee.User?, target: Target) {
    if (user == null) element(dav("unauthenticated")) else href(user, target)
}

/** RFC 3744 section 5.8. */
private fun XmlWriter.principalCollections(target: Target) {
    for (path in listOf(Principals.USERS, Principals.GROUPS)) {
        element(dav("href"), target.href(path, isCollection = true))
    }
}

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

/** The collection of principals at [path], which [id] identifies. */
internal fun principalCollection(target: Target, path: ResourcePath, principals: Principals, id: UUID?) =
    principalResource(target, path, true, principals, id) { put(RESOURCE_TYPE) { element(dav("collection")) } }

/** A [principal] with the properties that RFC 3744 section 4 asks for. */
internal fun principalResource(target: Target, principal: Grantee.Named, principals: Principals, id: UUID?) =
    principalResource(target, Principals.pathOf(principal), false, principals, id) {
        put(RESOURCE_TYPE) { element(dav("principal")) }
        put(DISPLAY_NAME) { text(principals.name(principal)) }
        put(dav("principal-URL")) { href(principal, target) }
        put(dav("alternate-URI-set")) {}
        put(dav("group-membership")) { for (group in principals.groupsOf(principal)) href(group, target) }
        if (principal is Grantee.Group) {
            put(dav("group-member-set")) { for (user in principals.membersOf(principal)) href(user, target) }
        }
    }

/** All of the properties of a principal, or of a collection of them, are protected. */
private fun principalResource(
    target: Target,
    path: ResourcePath,
    isCollection: Boolean,
    principals: Principals,
    id: UUID?,
    addProperties: MutableMap<QName, Write>.() -> Unit,
): PrincipalResource {
    val properties = LinkedHashMap<QName, Write>().apply(addProperties)
    val resource = PrincipalResource(target, path, isCollection, properties)
    properties += mapOf(
        CURRENT_USER to { currentUser(principals.current, target) },
        SUPPORTED_METHODS to { supportedMethods(principalMethods) },
        SUPPORTED_REPORTS to { supportedReports(resource) },
        SUPPORTED_LIVE_PROPERTIES to { supportedLiveProperties(properties.keys) },
        OWNER to {},
        GROUP to {},
        SUPPORTED_PRIVILEGES to { supportedPrivileges(isPrincipal = true) },
        CURRENT_PRIVILEGES to { onlyReadPrivilege() },
        ACL to { principalAcl(target) },
        ACL_RESTRICTIONS to {},
        INHERITED_ACLS to {},
        PRINCIPAL_COLLECTIONS to { principalCollections(target) },
    )
    if (id != null) properties[RESOURCE_ID] = resourceId(id)
    return resource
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

internal fun Element.propertyNames(): Set<QName> = childElements.mapTo(LinkedHashSet()) { it.qName }

/** Writes the `DAV:propstat` elements that answer [request] for [resource]. */
internal fun XmlWriter.properties(request: PropertyRequest, resource: Described, omitMissing: Boolean) {
    val wanted = when (request) {
        is PropertyRequest.Only -> request.named
        is PropertyRequest.All -> resource.names - resource.namesNotInAll + request.named
        PropertyRequest.Names -> resource.names
    }
    val found = wanted.mapNotNull { name -> resource.property(name)?.let { name to it } }.toMap()
    val missing = if (omitMissing) emptySet() else request.named - found.keys

    if (found.isNotEmpty() || missing.isEmpty()) {
        propstat(HttpStatusCode.OK) {
            for ((name, write) in found) if (request == PropertyRequest.Names) element(name) else write()
        }
    }
    missing(missing)
}

/** Writes the `DAV:propstat` elements for properties that a resource does not have. */
internal fun XmlWriter.missing(names: Collection<QName>) {
    // RFC 3253 section 3.11 has a condition for these, but RFC 4918 section 9.1 the status.
    val (unsupported, undefined) = names.partition { it in unsupportedVersioningProperties }
    if (undefined.isNotEmpty()) propstat(HttpStatusCode.NotFound) { undefined.forEach { element(it) } }
    if (unsupported.isNotEmpty()) {
        propstat(HttpStatusCode.NotFound, UNSUPPORTED_PROPERTY) { unsupported.forEach { element(it) } }
    }
}
