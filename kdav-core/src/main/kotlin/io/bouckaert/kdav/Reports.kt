package io.bouckaert.kdav

import io.bouckaert.kdav.storage.Change
import io.bouckaert.kdav.storage.Grantee
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.SyncResult
import io.ktor.http.HttpStatusCode
import org.w3c.dom.DOMException
import org.w3c.dom.Element
import java.util.IdentityHashMap
import javax.xml.XMLConstants.XMLNS_ATTRIBUTE_NS_URI
import javax.xml.namespace.QName

private const val WITHIN_LIMITS = "number-of-matches-within-limits"
private val EXPAND_PROPERTY = dav("expand-property")
private val ACL_PRINCIPALS = dav("acl-principal-prop-set")
private val PRINCIPAL_MATCH = dav("principal-match")
private val PRINCIPAL_SEARCH = dav("principal-property-search")
private val SEARCHABLE_PROPERTIES = dav("principal-search-property-set")
private val SYNC_COLLECTION = dav("sync-collection")
private val VERSION_TREE = dav("version-tree")

private val allReports = listOf(
    EXPAND_PROPERTY,
    ACL_PRINCIPALS,
    PRINCIPAL_MATCH,
    PRINCIPAL_SEARCH,
    SEARCHABLE_PROPERTIES,
    SYNC_COLLECTION,
    VERSION_TREE,
)

/** The reports that work on this. */
internal val Described.reports: List<QName> get() = allReports.filter { supports(it) }

private fun Described.supports(report: QName) = when (report) {
    PRINCIPAL_MATCH -> isCollection
    SYNC_COLLECTION -> canSync
    VERSION_TREE -> this is LocatedResource && (version ?: resource.versions) != null
    else -> report in allReports
}

private val Described.canSync: Boolean get() = (this as? LocatedResource)?.resource?.sync != null

/** What a REPORT asks for. Where [properties] is null, it asks only which resources there are. */
internal sealed interface Report {
    /** RFC 3253 section 3.8. */
    class Expansion(val properties: List<ExpandedProperty>) : Report

    /** RFC 3744 section 9.2. */
    class AclPrincipals(val properties: Set<QName>?) : Report

    /** RFC 3744 section 9.3. If there is a [property], it leads to the principal that has to match. */
    class PrincipalMatch(val property: QName?, val properties: Set<QName>?) : Report

    /** RFC 3744 section 9.4. The name must contain all of [texts], or if that is null nothing can match. */
    class PrincipalSearch(val texts: List<String>?, val isEverywhere: Boolean, val properties: Set<QName>?) : Report

    /** RFC 3744 section 9.5. */
    data object SearchableProperties : Report

    /** RFC 6578 section 3. Without a [token], it asks for everything. */
    class Sync(val token: String?, val recurse: Boolean, val limit: Int, val properties: Set<QName>) : Report

    /** RFC 3253 section 3.7. */
    class VersionTree(val properties: Set<QName>?) : Report
}

/** A property to report. If it has [properties], those of whatever its URLs lead to replace the URLs. */
internal class ExpandedProperty(val name: QName, val properties: List<ExpandedProperty>)

/** The report on [resource] that is in the [body] of a request. */
internal fun parseReport(body: ByteArray, resource: Described): Report {
    val root = parseXml(body)
    if (!resource.supports(root.qName)) throw DavException(HttpStatusCode.Forbidden, "supported-report")
    val properties = root.child(dav("prop"))?.propertyNames()
    return when (root.qName) {
        EXPAND_PROPERTY -> Report.Expansion(root.expandedProperties())
        ACL_PRINCIPALS -> Report.AclPrincipals(properties)
        PRINCIPAL_MATCH -> {
            val property = root.child(dav("principal-property"))
            if ((property == null) == (root.child(dav("self")) == null)) throw DavException(HttpStatusCode.BadRequest)
            Report.PrincipalMatch(property?.run { propertyNames().singleOrNull() ?: badRequest() }, properties)
        }
        PRINCIPAL_SEARCH -> Report.PrincipalSearch(
            root.searchTexts(),
            isEverywhere = root.child(dav("apply-to-principal-collection-set")) != null,
            properties,
        )
        SYNC_COLLECTION -> root.sync()
        VERSION_TREE -> Report.VersionTree(properties)
        else -> Report.SearchableProperties
    }
}

private fun Element.sync(): Report.Sync {
    fun only(name: QName) = childElements.singleOrNull { it.qName == name } ?: badRequest()
    val recurse = when (only(dav("sync-level")).textContent.trim()) {
        "1" -> false
        "infinite" -> true
        else -> badRequest()
    }
    val limit = child(dav("limit"))?.run { (child(dav("nresults")) ?: badRequest()).textContent.trim() }
    if (limit != null && (limit.isEmpty() || limit.any { it !in '0'..'9' })) badRequest()
    // No token could stand for the state after no progress at all, so that would never end.
    if (limit != null && limit.all { it == '0' }) throw DavException(HttpStatusCode.InsufficientStorage, WITHIN_LIMITS)
    return Report.Sync(
        only(SYNC_TOKEN).textContent.trim().ifEmpty { null },
        recurse,
        limit = limit?.toIntOrNull() ?: Int.MAX_VALUE,
        only(dav("prop")).propertyNames(),
    )
}

private fun badRequest(): Nothing = throw DavException(HttpStatusCode.BadRequest)

private fun Element.expandedProperties(): List<ExpandedProperty> =
    childElements.filter { it.qName == dav("property") }.map {
        val name = it.getAttribute("name").ifEmpty { badRequest() }
        val namespace = if (it.hasAttribute("namespace")) it.getAttribute("namespace") else DAV_NAMESPACE
        // The response repeats these. No element can be in that namespace.
        if (!isXmlName(name) || namespace == XMLNS_ATTRIBUTE_NS_URI) badRequest()
        ExpandedProperty(QName(namespace, name), it.expandedProperties())
    }.distinctBy { it.name }

private fun isXmlName(name: String) = ':' !in name && try {
    davElement(dav(name), "")
    true
} catch (_: DOMException) {
    false
}

/** Null if a property is to be searched that cannot be. */
private fun Element.searchTexts(): List<String>? {
    val searches = childElements.filter { it.qName == dav("property-search") }.ifEmpty { badRequest() }.map {
        val names = it.child(dav("prop"))?.propertyNames().orEmpty().ifEmpty { badRequest() }
        names to (it.child(dav("match")) ?: badRequest()).textContent
    }
    return if (searches.all { (names, _) -> names == setOf(DISPLAY_NAME) }) searches.map { it.second } else null
}

/** The value of `DAV:principal-search-property-set`. */
internal fun XmlWriter.searchableProperties() = element(dav("principal-search-property")) {
    element(dav("prop")) { element(DISPLAY_NAME) }
    raw("<D:description xml:lang=\"en\">Name of the Linux user or group</D:description>")
}

/**
 * How to answer a request for the properties of resources. [server] is the start of its URLs, and [host] is the part
 * of that which names the server.
 */
internal class AnswerStyle(
    val server: String,
    val host: String,
    /** Whether redirect references are to be reported themselves, and not where they lead. */
    val showsReferences: Boolean,
    /** Whether to leave out properties that a resource does not have. */
    val omitsMissing: Boolean,
)

/** Writes a `DAV:response` with the [properties] of [resource], unless the user may not read it, or is sent on. */
internal inline fun XmlWriter.answer(resource: Described, style: AnswerStyle, properties: XmlWriter.() -> Unit) {
    val redirect = resource.redirect?.takeUnless { style.showsReferences }
    response(resource.href) {
        if (!resource.isReadable) {
            status(HttpStatusCode.Forbidden)
            element(dav("error")) { needPrivileges(listOf(MissingPrivilege(resource.href, Privilege.Read.label))) }
        } else if (redirect != null) {
            status(redirect.status)
            element(dav("location")) { element(dav("href"), redirect.location(style.server + resource.href)) }
        } else {
            properties()
        }
    }
}

/** Writes what is in the `DAV:multistatus` for reports. */
internal class ReportWriter(
    private val out: XmlWriter,
    private val resources: Resources,
    private val principals: Principals,
    private val style: AnswerStyle,
) {
    /** How much more can be written to expand properties. Otherwise a small request could ask for a huge response. */
    private var room = MAX_EXPANSION

    suspend fun expansion(resource: Described, properties: List<ExpandedProperty>) =
        out.answer(resource, style) { expand(resource, properties) }

    suspend fun aclPrincipals(resource: Described, properties: Set<QName>?) {
        val permissions = (resource as? LocatedResource)?.resource?.permissions ?: return
        val grantees = listOf(Grantee.Owner) + permissions.aces().map { it.grantee }
        val named = grantees.mapNotNull {
            when (it) {
                Grantee.Owner -> Grantee.User(permissions.owner)
                Grantee.OwningGroup -> Grantee.Group(permissions.group)
                Grantee.Others -> null
                is Grantee.Named -> it
            }
        }
        for (principal in named.distinct()) principal(principal, properties)
    }

    suspend fun matches(members: List<Described>, property: QName?, properties: Set<QName>?) =
        resources.walk(members, recurse = true) { member ->
            if (member.isReadable && isCurrentUser(member, property)) {
                out.answer(member, style) { propertiesOrStatus(member, properties) }
            }
        }

    suspend fun search(resource: Described, report: Report.PrincipalSearch) {
        val texts = report.texts ?: return
        val collections =
            if (report.isEverywhere) listOf(Principals.USERS, Principals.GROUPS) else listOf(resource.path)
        for (principal in collections.flatMap { principals.members(it) }) {
            val name = principals.name(principal)
            if (texts.all { name.contains(it, ignoreCase = true) }) principal(principal, report.properties)
        }
    }

    /** The [result] for [collection], with properties as they are now, which can be newer. */
    suspend fun sync(collection: Described, report: Report.Sync, result: SyncResult) {
        var removed: ResourcePath? = null
        for (change in result.changes) {
            // Clients know that nothing is left in there.
            if (removed != null && change.path.isWithin(removed)) continue
            val resource = if (change.kind == Change.Kind.Removed) null else findIfReachable(change.path)
            when {
                resource == null -> {
                    removed = change.path
                    // Something could have been deleted just now, but the first report must not say so.
                    if (report.token != null) {
                        val href = collection.target.href(change.path, change.isCollection)
                        out.response(href) { status(HttpStatusCode.NotFound) }
                    }
                }
                change.kind == Change.Kind.NotCovered -> out.response(resource.href) {
                    status(HttpStatusCode.Forbidden)
                    val hasOwnReport = resource.isReadable && resource.canSync
                    val condition = if (hasOwnReport) "sync-traversal-supported" else "supported-report"
                    element(dav("error")) { element(dav(condition)) }
                }
                // Section 3.2 wants properties, even for something that only sends clients on or may not be read.
                resource.isReadable ->
                    out.response(resource.href) { propertiesOrStatus(resource, report.properties) }
                else -> out.response(resource.href) { unreadable(resource, report.properties) }
            }
        }
        if (!result.isComplete) {
            out.response(collection.href) {
                status(HttpStatusCode.InsufficientStorage)
                element(dav("error")) { element(dav(WITHIN_LIMITS)) }
            }
        }
        out.element(SYNC_TOKEN, result.token)
    }

    fun versions(versions: List<Described>, properties: Set<QName>?) {
        for (version in versions) out.answer(version, style) { propertiesOrStatus(version, properties) }
    }

    private fun XmlWriter.unreadable(resource: Described, properties: Set<QName>) = element(dav("propstat")) {
        element(dav("prop")) { properties.forEach { element(it) } }
        status(HttpStatusCode.Forbidden)
        element(dav("error")) { needPrivileges(listOf(MissingPrivilege(resource.href, Privilege.Read.label))) }
    }

    private suspend fun findIfReachable(path: ResourcePath): Described? = try {
        resources.find(path)
    } catch (_: DavException) {
        null
    } catch (_: StoreException) {
        null
    }

    private suspend fun principal(principal: Grantee.Named, properties: Set<QName>?) {
        val resource = checkNotNull(resources.find(Principals.pathOf(principal)))
        out.answer(resource, style) { propertiesOrStatus(resource, properties) }
    }

    fun XmlWriter.propertiesOrStatus(resource: Described, names: Set<QName>?) {
        if (names == null) status(HttpStatusCode.OK)
        else properties(PropertyRequest.Only(names), resource, style.omitsMissing)
    }

    /** Whether [resource] is a principal that matches the current user, or its [property] leads to one. */
    private fun isCurrentUser(resource: Described, property: QName?): Boolean {
        val paths = if (property == null) {
            listOf(resource.path)
        } else {
            val hrefs = resource.property(property)?.let { hrefs(parse(it)) }.orEmpty()
            hrefs.mapNotNull { resolve(resource, it.textContent)?.path }
        }
        return paths.any { path -> Principals.at(path)?.let { principals.isCurrent(it) } == true }
    }

    private fun resolve(resource: Described, url: String): Target? = try {
        resource.target.resolve(url.trim(), style.host)
    } catch (_: DavException) {
        null
    }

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
        val element = parse(property)
        val responses = IdentityHashMap<Element, String>()
        for (href in hrefs(element)) responses[href] = nested(resource, href.textContent, properties)
        return { copy(element) { responses[it] } }
    }

    private suspend fun nested(from: Described, url: String, properties: List<ExpandedProperty>): String {
        val text = buildString {
            val writer = XmlWriter(this)
            val problem = try {
                val resource = if (room > 0) resolve(from, url)?.let { resources.find(it.path) } else null
                if (resource == null) {
                    if (room > 0) HttpStatusCode.NotFound else HttpStatusCode.InsufficientStorage
                } else {
                    writer.answer(resource, style) { expand(resource, properties) }
                    null
                }
            } catch (e: DavException) {
                e.status
            }
            if (problem != null) writer.response(url.trim()) { status(problem) }
        }
        room -= text.length
        return text
    }

    private fun hrefs(element: Element): List<Element> =
        element.childElements.flatMap { if (it.qName == dav("href")) listOf(it) else hrefs(it) }

    /** The element that [property] writes. */
    private fun parse(property: Write): Element {
        val document = buildString { XmlWriter(this).document("prop") { property() } }
        return parseDocument(document.toByteArray()).childElements.single()
    }

    private companion object {
        const val MAX_EXPANSION = 8 * 1024 * 1024
    }
}
