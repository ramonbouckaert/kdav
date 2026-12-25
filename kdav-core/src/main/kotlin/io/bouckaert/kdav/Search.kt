package io.bouckaert.kdav

import io.bouckaert.kdav.storage.ResourcePath
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import org.w3c.dom.Element
import java.util.PriorityQueue
import javax.xml.XMLConstants.W3C_XML_SCHEMA_NS_URI
import javax.xml.namespace.QName

/** The only query grammar, which every server must support (RFC 5323 section 5). */
internal val BASIC_SEARCH = dav("basicsearch")

/** For the `DASL` header (RFC 5323 section 3.2). */
internal const val GRAMMARS = "<DAV:basicsearch>"

/** Where to search (RFC 5323 section 5.4). */
internal class SearchScope(val href: String, val depth: Int, val includesVersions: Boolean) {
    /** Whether this has everything in it that the [other] has, if they start at the same resource. */
    fun covers(other: SearchScope): Boolean =
        depth >= other.depth && (includesVersions || !other.includesVersions)
}

/** How many there can be in a search. Everything beneath each of them has to be looked at. */
private const val MAX_SCOPES = 100

/** The body of a SEARCH (RFC 5323 section 2.2.2). */
internal sealed class SearchRequest(val scopes: List<SearchScope>) {
    /** Asks what queries can have in them (section 4). */
    class Discovery(scopes: List<SearchScope>) : SearchRequest(scopes)

    /** Asks for the [properties] of everything that meets the [condition], if there is one. */
    class Query(
        scopes: List<SearchScope>,
        val properties: PropertyRequest,
        val condition: Condition?,
        val order: SortOrder?,
        val limit: Int,
    ) : SearchRequest(scopes)
}

/** Some of the scopes cannot be searched: these, with the reason. */
internal class InvalidScopesException(val scopes: List<Pair<SearchScope, HttpStatusCode>>) :
    DavException(HttpStatusCode.Conflict, "search-scope-valid")

internal fun parseSearch(body: ByteArray): SearchRequest {
    val root = parseXml(body)
    val isDiscovery = root.qName == dav("query-schema-discovery")
    if (!isDiscovery && root.qName != dav("searchrequest")) badRequest()
    val query = root.childElements.singleOrNull() ?: badRequest()
    if (query.qName != BASIC_SEARCH) throw DavException(HttpStatusCode.Forbidden, "search-grammar-supported")
    val scopes = query.child(dav("from"))?.childElements.orEmpty().filter { it.qName == dav("scope") }
        .ifEmpty { badRequest() }.map { it.searchScope() }
    if (scopes.size > MAX_SCOPES) unprocessable()
    if (isDiscovery) return SearchRequest.Discovery(scopes)
    return SearchRequest.Query(
        scopes,
        properties = query.child(dav("select"))?.selection() ?: badRequest(),
        condition = query.child(dav("where"))?.condition(),
        order = query.child(dav("orderby"))?.let { SortOrder(it) },
        limit = query.child(dav("limit"))?.let { it.child(dav("nresults"))?.count() ?: badRequest() } ?: Int.MAX_VALUE,
    )
}

private fun Element.searchScope() = SearchScope(
    childElements.singleOrNull { it.qName == dav("href") }?.textContent?.trim() ?: badRequest(),
    depth = when (child(dav("depth"))?.textContent?.trim()) {
        "0" -> 0
        "1" -> 1
        "infinity" -> Int.MAX_VALUE
        else -> badRequest()
    },
    includesVersions = child(dav("include-versions")) != null,
)

private fun Element.selection(): PropertyRequest {
    val selection = childElements.singleOrNull { it.qName == dav("prop") || it.qName == dav("allprop") } ?: badRequest()
    return if (selection.localName == "prop") PropertyRequest.Only(selection.propertyNames())
    else PropertyRequest.All(emptySet())
}

/** Also for numbers that are too big, because there cannot be so many of anything. */
private fun Element.count(): Int {
    val text = textContent.trim()
    if (text.isEmpty() || text.any { it !in '0'..'9' }) badRequest()
    return text.toIntOrNull() ?: Int.MAX_VALUE
}

/** What is in a [scope]: the [resource] itself, and the [members] that it has, if they are to be searched. */
internal class SearchPlace(val scope: SearchScope, val resource: Described, val members: List<Described>)

/** Carries out a [query] in these [places]. */
internal class Search(
    private val resources: Resources,
    private val query: SearchRequest.Query,
    private val places: List<SearchPlace>,
) {
    /** What has been found already that might come up again, by path and by ID. */
    private val found = HashSet<Any>()

    /** Passes what it finds to [report]. The result is false if there is more than kdav can put in order. */
    suspend fun run(report: suspend (Described) -> Unit): Boolean {
        if (query.order == null || query.limit == 0) {
            matches(query.limit).collect { report(it) }
            return true
        }
        val sorted = SortedResults(query.order, minOf(query.limit, MAX_SORTED))
        matches(Int.MAX_VALUE).collect { sorted.add(it) }
        // All of them at once could be too much for the memory, so only their paths were kept.
        for (path in sorted.paths()) resources.findIfReachable(path)?.let { report(it) }
        return sorted.isComplete || query.limit <= MAX_SORTED
    }

    private fun matches(limit: Int): Flow<Described> {
        if (limit == 0) return emptyFlow()
        return candidates().filter { (query.condition == null || query.condition.test(it) == true) && isNew(it) }
            .take(limit)
    }

    private fun candidates(): Flow<Described> = flow {
        for (place in places) {
            suspend fun visit(resource: Described) {
                emit(resource)
                val isFile = resource is LocatedResource && !resource.isCollection && resource.version == null
                if (place.scope.includesVersions && isFile && resource.isReadable) {
                    resources.versions(resource).forEach { emit(it) }
                }
            }
            visit(place.resource)
            resources.walk(place.members, recurse = place.scope.depth > 1) { visit(it) }
        }
    }

    /** Whether this is not one that has been found already, at this or another URL (RFC 5323 section 2.3). */
    private fun isNew(resource: Described): Boolean {
        val file = (resource as? LocatedResource)?.resource
        val id = if (file?.hasOtherBindings == true) file.id else null
        return (places.size == 1 || found.add(resource.path)) && (id == null || found.add(id))
    }

    private companion object {
        const val MAX_SORTED = 100_000
    }
}

/** Keeps the first [size] of any number of resources, in this [order]. */
private class SortedResults(private val order: SortOrder, private val size: Int) {
    private class Result(val keys: List<Scalar?>, val number: Int, val path: ResourcePath)

    private val byOrder = Comparator<Result> { some, others -> order.compare(some.keys, others.keys) }
        .thenComparingInt { it.number }

    /** The last one comes out first. */
    private val results = PriorityQueue(byOrder.reversed())
    private var count = 0
    val isComplete: Boolean get() = count <= size

    fun add(resource: Described) {
        results += Result(order.keys(resource), count++, resource.path)
        if (results.size > size) results.remove()
    }

    fun paths(): List<ResourcePath> = results.sortedWith(byOrder).map { it.path }
}

/** The value of `DAV:supported-query-grammar-set` (RFC 5323 section 3.3). */
internal fun XmlWriter.supportedGrammars() =
    element(dav("supported-query-grammar")) { element(dav("grammar")) { element(BASIC_SEARCH) } }

/** Describes what queries can have in them, which is the same everywhere (RFC 5323 section 5.19). */
internal fun XmlWriter.basicSearchSchema() = element(dav("basicsearchschema")) {
    element(dav("properties")) {
        for ((type, names) in searchableProperties) {
            describe(type) { element(dav("prop")) { names.forEach { element(it) } } }
        }
        describe(null) { element(dav("any-other-property")) }
    }
    element(dav("operators")) {
        // The operators themselves are not optional, but typed literals are.
        for (name in listOf("eq", "lt", "lte", "gt", "gte")) operator(name, "operand-property", "operand-typed-literal")
        operator("like", "operand-property", "operand-literal")
        operator("language-defined", "operand-property")
        operator("language-matches", "operand-property", "operand-literal")
    }
}

private fun XmlWriter.describe(datatype: String?, properties: XmlWriter.() -> Unit) = element(dav("propdesc")) {
    properties()
    if (datatype != null) element(dav("datatype")) { element(QName(W3C_XML_SCHEMA_NS_URI, datatype)) }
    for (use in listOf("searchable", "selectable", "sortable")) element(dav(use))
}

private fun XmlWriter.operator(name: String, vararg operands: String) =
    element(dav("opdesc")) { (listOf(name) + operands).forEach { element(dav(it)) } }
