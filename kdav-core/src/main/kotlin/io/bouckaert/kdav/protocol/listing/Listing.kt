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
 * `kdav-web`, `{path}` stands for the path of the collection, `{rows}` for its members, `{version}` for the version of
 * those, and `{can}` for what to offer.
 *
 * There can be thousands of rows, so they have nothing twice, nor anything that the style and the script can do without:
 * no end tags that HTML makes optional, no classes, and only the last part of each URL.
 */
internal class Listing(
    private val urls: Urls,
    private val user: User?,
    private val path: ResourcePath,
    private val collection: Resource,
    private val hasTrailingSlash: Boolean,
    members: List<Member>,
    parameters: Parameters,
) {
    private val order = Order.of(parameters)

    val rows: ListingRows = ListingRows(
        listOfNotNull(if (path.isRoot) null else parentRow()) +
            members.map { Row(it, isReadable = user.has(Privilege.Read, it.resource)) }
                .sortedWith(order.comparator).map { line(link(it), it.size, it.modified) },
    )

    /** Writes the whole page. */
    fun writeTo(out: Appendable) {
        val title = urls.href(path, isCollection = true).decodeURLPart().escapeHTML()
        val (start, end) = ListingFiles.page.split("{rows}")
        val files = urls.href(ListingFiles.ROOT, isCollection = true)
        val urlOfFiles = Regex.escapeReplacement(files)
        val head = start.replace(fileUrl, urlOfFiles).replace("{can}", can).replace("{version}", rows.version)
        // Without a slash at the end of its own URL, the relative ones would lead to the wrong place.
        val base = "<head><base href=\"${urls.href(path, isCollection = true).escapeHTML()}\">"
        out.append((if (hasTrailingSlash) head else head.replace("<head>", base)).replace("{path}", title))
        rows.writeTo(out)
        out.append(end)
    }

    private fun parentRow(): String {
        val parent = "../" + order.query
        return line("""<a href="${parent.escapeHTML()}">Parent directory/</a>""", null, null, " class=parent")
    }

    /** What the page should offer. Whether it is really possible turns out when somebody tries. */
    private val can: String
        get() = mapOf(Privilege.Bind to "add", Privilege.Unbind to "remove")
            .filterKeys { user.has(it, collection) }.values.joinToString(" ")

    private fun link(row: Row): String {
        val end = if (row.isCollection) "/" else ""
        // What is before a colon would be the scheme of the URL.
        val href = row.name.encodeURLPathPart().replace(":", "%3A") + end + if (row.isCollection) order.query else ""
        return """<a href="${href.escapeHTML()}">${row.name.escapeHTML()}$end</a>"""
    }

    /** The [query] is empty if the page was opened without one. Links to other collections repeat it. */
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
        /** Where the page has the relative URL of one of the [ListingFiles]. */
        val fileUrl = Regex("""(?<= (?:href|src)=")\./""")

        fun line(link: String, size: Long?, modified: Instant?, attributes: String = ""): String =
            "<tr$attributes><td>$link<td>${size?.let(::sizeText) ?: "-"}<td>${modified?.let(::timeText) ?: "-"}"
    }
}
