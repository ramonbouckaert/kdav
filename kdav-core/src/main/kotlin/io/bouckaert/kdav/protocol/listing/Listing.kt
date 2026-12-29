package io.bouckaert.kdav.protocol.listing

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.User
import io.bouckaert.kdav.protocol.access.privilege.has
import io.bouckaert.kdav.protocol.resource.hasContent
import io.bouckaert.kdav.protocol.resource.pastModified
import io.bouckaert.kdav.protocol.url.Urls
import io.bouckaert.kdav.storage.Member
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.ktor.http.Parameters
import io.ktor.http.decodeURLPart
import io.ktor.http.encodeURLPathPart
import io.ktor.util.escapeHTML
import java.time.Instant

/**
 * A page on which people can look through the [collection] at [path] with a browser, and change it. In the page from
 * `kdav-web`, `{path}` stands for the path of the collection, `{rows}` for its members, and `{can}` for what to offer.
 *
 * There can be thousands of rows, so nothing waits for all of them. They come in any order, and the script puts them in
 * the right one. For that, it needs sizes and times as they are. Browsers without JavaScript are sent on to a page that
 * [isSorted], which has to be complete before it can start.
 *
 * Rows have nothing twice, nor anything that the style and the script can do without: no end tags that HTML makes
 * optional, no classes, and only the last part of each URL.
 */
internal class Listing(
    private val urls: Urls,
    private val user: User?,
    private val path: ResourcePath,
    private val collection: Resource,
    private val hasTrailingSlash: Boolean,
    parameters: Parameters,
) {
    val isSorted: Boolean = parameters["action"] == SORTED

    private val order = Order.of(parameters)
    private val page = ListingFiles.page.split("{rows}")

    /** What comes before the rows. */
    val start: String
        get() {
            val url = urls.href(path, isCollection = true)
            val urlOfFiles = Regex.escapeReplacement(urls.href(ListingFiles.ROOT, isCollection = true))
            // Without a slash at the end of its own URL, the relative ones would lead to the wrong place.
            val base = if (hasTrailingSlash) "" else "<base href=\"${url.escapeHTML()}\">"
            return page.first().replace(fileUrl, urlOfFiles).replace("{can}", can)
                .replace("<head>", "<head>" + base + if (isSorted) "" else linkToSorted())
                .replace("{path}", url.decodeURLPart().escapeHTML())
        }

    /** What comes after the rows. */
    val end: String get() = page.last()

    private fun linkToSorted(): String {
        val query = (if (order.query.isEmpty()) "?" else order.query + "&") + "action=$SORTED"
        return """<noscript><meta http-equiv="refresh" content="0;url=${query.escapeHTML()}"></noscript>"""
    }

    /** The row that leads to the collection that this one is in, if there is one. */
    val parentRow: String?
        get() {
            if (path.isRoot) return null
            val parent = "../" + linkQuery
            return line("""<a href="${parent.escapeHTML()}">Parent directory/</a>""", "-", "-", " class=parent")
        }

    /** A row for each of the [members], in the same order. */
    fun rows(members: List<Member>): List<String> = members.map { row(it).toHtml(Long::toString, ::exactTimeText) }

    /** A row for each of the [members], in the order that the URL of the page says, with sizes and times for people. */
    fun sortedRows(members: List<Member>): List<String> =
        members.map { row(it) }.sortedWith(order.comparator).map { it.toHtml(::sizeText, ::timeText) }

    private fun row(member: Member) = Row(member, isReadable = user.has(Privilege.ReadProperties, member.resource))

    /** Links to collections repeat the order. The script does that itself, because it can change that. */
    private val linkQuery: String get() = if (isSorted) order.query else ""

    /** What the page should offer. Whether it is really possible turns out when somebody tries. */
    private val can: String
        get() = mapOf(Privilege.Bind to "add", Privilege.Unbind to "remove")
            .filterKeys { user.has(it, collection) }.values.joinToString(" ")

    private fun Row.toHtml(sizeText: (Long) -> String, timeText: (Instant) -> String): String {
        val slash = if (isCollection) "/" else ""
        // What is before a colon would be the scheme of the URL.
        val href = name.encodeURLPathPart().replace(":", "%3A") + slash + if (isCollection) linkQuery else ""
        val link = """<a href="${href.escapeHTML()}">${name.escapeHTML()}$slash</a>"""
        return line(link, size?.let(sizeText) ?: "-", modified?.let(timeText) ?: "-")
    }

    /** The [query] is empty if the page was opened without one. */
    private class Order private constructor(val comparator: Comparator<Row>, val query: String) {
        companion object {
            private val byName = compareBy<Row, String>(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { it.name }

            /** By the names that Apache and nginx use for them too. */
            private val columns = mapOf("N" to byName, "S" to compareBy { it.size }, "M" to compareBy { it.modified })

            /** Collections come first. Without a column that exists, the newest come first. */
            fun of(parameters: Parameters): Order {
                val column = parameters["C"]?.takeIf { it in columns }
                val isDescending = column == null || parameters["O"] == "D"
                val ascending = columns.getValue(column ?: "M")
                val comparator = compareByDescending<Row> { it.isCollection }
                    .then(if (isDescending) ascending.reversed() else ascending)
                    .then(byName)
                val query = if (column == null) "" else "?C=$column&O=${if (isDescending) "D" else "A"}"
                return Order(comparator, query)
            }
        }
    }

    /** What a user may know about a member. If it is not [isReadable], that is only its URL. */
    private class Row(member: Member, isReadable: Boolean) {
        val name = member.name
        val isCollection = member.resource.isCollection
        val size = member.resource.length.takeIf { isReadable && member.resource.hasContent }
        val modified = member.resource.pastModified.takeIf { isReadable }
    }

    private companion object {
        const val SORTED = "sorted"

        /** Where the page has the relative URL of one of the [ListingFiles]. */
        val fileUrl = Regex("""(?<= (?:href|src)=")\./""")

        fun line(link: String, size: String, modified: String, attributes: String = ""): String =
            "<tr$attributes><td>$link<td>$size<td>$modified"
    }
}
