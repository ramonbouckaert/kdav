package io.bouckaert.kdav

import io.bouckaert.kdav.storage.Member
import io.bouckaert.kdav.storage.Resource
import io.ktor.http.ContentType
import io.ktor.http.Parameters
import io.ktor.http.decodeURLPart
import io.ktor.http.withCharset
import io.ktor.util.escapeHTML
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

internal val listingContentType = ContentType.Text.Html.withCharset(Charsets.UTF_8)

/** Where the page has the relative URL of one of the [ListingFiles]. */
private val fileUrl = Regex("""(?<= (?:href|src)=")\./""")

private val dateFormat = DateTimeFormatter.ofPattern("dd MMM yyyy HH:mm", Locale.ENGLISH)

private const val KIBI = 1024

/**
 * A page on which people can look through the [collection] at [target] with a browser, and change it. In the page from
 * `kdav-web`, `{path}` stands for the path of the collection, `{rows}` for its members, and `{can}` for what to offer.
 */
internal class Listing(
    private val target: Target,
    private val collection: Resource,
    members: List<Member>,
    private val user: User?,
    parameters: Parameters,
) {
    private val order = Order.of(parameters)
    private val rows = members.map { Row(it, isReadable = user.has(Privilege.Read, it.resource)) }

    fun writeTo(out: Appendable) {
        val path = target.href(target.path, isCollection = true).decodeURLPart().escapeHTML()
        val (start, end) = ListingFiles.page.split("{rows}")
        val files = target.href(ListingFiles.ROOT, isCollection = true)
        out.append(start.replace(fileUrl, Regex.escapeReplacement(files)).replace("{can}", can).replace("{path}", path))
        if (!target.path.isRoot) {
            val parent = target.href(target.path.parent, isCollection = true) + order.query
            out.row("""<a href="${parent.escapeHTML()}">Parent directory/</a>""", null, null, " class=\"parent\"")
        }
        for (row in rows.sortedWith(order.comparator)) out.row(link(row), row.size, row.modified)
        out.append(end)
    }

    /** What the page should offer. Whether it is really possible turns out when somebody tries. */
    private val can: String
        get() = mapOf(Privilege.Bind to "add", Privilege.Unbind to "remove")
            .filterKeys { user.has(it, collection) }.values.joinToString(" ")

    private fun link(row: Row): String {
        val href = target.href(target.path / row.name, row.isCollection)
        val name = row.name.escapeHTML()
        return if (row.isCollection) {
            """<a class="folder" href="${(href + order.query).escapeHTML()}" title="$name">$name/</a>"""
        } else {
            """<a href="${href.escapeHTML()}" title="$name">$name</a>"""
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

/** The [query] is empty if the page was opened without one. Links to other collections repeat it. */
private class Order(val comparator: Comparator<Row>, val query: String) {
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
            return Order(comparator, if (column == null) "" else "?C=$column&O=${if (isDescending) "D" else "A"}")
        }
    }
}

private fun Appendable.row(link: String, size: Long?, modified: Instant?, attributes: String = "") {
    append("<tr$attributes><td class=\"link\">$link</td>")
    append("<td class=\"size\">${size?.let(::sizeText) ?: "-"}</td>")
    append("<td class=\"date\">${modified?.let(::timeElement) ?: "-"}</td></tr>\n")
}

/** Shows the time as it is on the server. The script changes that to the time where the user is. */
private fun timeElement(time: Instant): String {
    val local = time.atZone(ZoneId.systemDefault()).format(dateFormat)
    return """<time datetime="${time.truncatedTo(ChronoUnit.SECONDS)}">$local</time>"""
}

/** Like `944 B` or `53.7 KiB`. */
private fun sizeText(bytes: Long): String {
    if (bytes < KIBI) return "$bytes B"
    var size = bytes.toDouble() / KIBI
    val units = "KMGTPE".iterator()
    var unit = units.next()
    while (size >= KIBI - 0.05) { // it would be rounded to 1024.0
        size /= KIBI
        unit = units.next()
    }
    return "%.1f %ciB".format(Locale.ROOT, size, unit)
}
