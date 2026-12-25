package io.bouckaert.kdav

import io.bouckaert.kdav.storage.Placement
import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.ResourcePath
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLDecodeException
import io.ktor.http.decodeURLPart
import org.w3c.dom.Element

internal const val ORDERING_TYPE_HEADER = "Ordering-Type"
internal const val POSITION = "Position"
internal val ORDERING_TYPE = dav("ordering-type")

/** The ordering type of a collection whose members are in no particular order. */
private const val UNORDERED = "DAV:unordered"
private val whitespace = Regex("[ \t]+")

/** Whether [uri] can be the ordering type of a collection that is ordered (RFC 3648 section 4.1.1). */
internal fun isOrderingType(uri: String): Boolean =
    UriReference.parse(uri)?.isAbsolute == true && !uri.equals(UNORDERED, ignoreCase = true)

/** What to call the [type] of a collection's ordering, which is null if it has none. */
internal fun orderingTypeUri(type: String?): String = type ?: UNORDERED

/** The ordering type that [uri] in a request stands for, or null for a collection that is not to be ordered. */
internal fun parseOrderingType(uri: String): String? = when {
    uri.equals(UNORDERED, ignoreCase = true) -> null
    isOrderingType(uri) -> uri
    else -> throw DavException(HttpStatusCode.BadRequest)
}

/** The value of a Position header (RFC 3648 section 6.1). */
internal fun parsePosition(value: String): Position {
    val words = value.trim().split(whitespace)
    return when (words.first().lowercase() to words.size) {
        "first" to 1 -> Position.First
        "last" to 1 -> Position.Last
        "before" to 2 -> Position.Before(decodeSegment(words[1]))
        "after" to 2 -> Position.After(decodeSegment(words[1]))
        else -> throw DavException(HttpStatusCode.BadRequest)
    }
}

private fun decodeSegment(segment: String): String = try {
    segment.decodeURLPart()
} catch (_: URLDecodeException) {
    throw DavException(HttpStatusCode.BadRequest)
}

/** The body of an ORDERPATCH (RFC 3648 section 7). */
internal class OrderRequest(body: ByteArray) {
    private val root = parseXml(body)

    init {
        if (root.qName != dav("orderpatch")) throw DavException(HttpStatusCode.BadRequest)
    }

    private val requestedType = root.child(ORDERING_TYPE)?.let { it.required("href").textContent.trim() }

    /** The changes to make, in this order. */
    val placements: List<Placement> = root.childElements.filter { it.qName == dav("order-member") }.map { member ->
        val name = member.segment().takeIf { ResourcePath.isLegal(it) } ?: throw DavException(HttpStatusCode.BadRequest)
        Placement(name, position(member.required("position")))
    }

    /** The ordering type to give to a collection that has the type [current]. */
    fun orderingType(current: String?): String? =
        if (requestedType == null) current else parseOrderingType(requestedType)

    private fun position(element: Element): Position {
        val positions = element.childElements.mapNotNull {
            when (it.qName) {
                dav("first") -> Position.First
                dav("last") -> Position.Last
                dav("before") -> Position.Before(it.segment())
                dav("after") -> Position.After(it.segment())
                else -> null
            }
        }
        return positions.singleOrNull() ?: throw DavException(HttpStatusCode.BadRequest)
    }

    private fun Element.segment() = decodeSegment(required("segment").textContent.trim())

    private fun Element.required(name: String) =
        child(dav(name)) ?: throw DavException(HttpStatusCode.BadRequest)
}
