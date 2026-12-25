package io.bouckaert.kdav.protocol.listing

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.User
import io.bouckaert.kdav.protocol.access.privilege.has
import io.bouckaert.kdav.protocol.url.Urls
import io.bouckaert.kdav.storage.Member
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.ktor.http.Parameters
import io.ktor.http.decodeURLPart
import io.ktor.util.escapeHTML
import java.time.Instant

/**
 * A page on which people can look through the [collection] at [path] with a browser, and change it. In the page from
 * `kdav-web`, `{path}` stands for the path of the collection, `{rows}` for its members, and `{can}` for what to offer.
 */
internal class Listing(
    private val urls: Urls,
    private val user: User?,
    private val path: ResourcePath,
    private val collection: Resource,
    members: List<Member>,
    parameters: Parameters,
) {
    private val order = ListingOrder.of(parameters)
    private val rows = members.map { ListingRow(it, isReadable = user.has(Privilege.Read, it.resource)) }

    fun writeTo(out: Appendable) {
        val title = urls.href(path, isCollection = true).decodeURLPart().escapeHTML()
        val (start, end) = ListingFiles.page.split("{rows}")
        val files = urls.href(ListingFiles.ROOT, isCollection = true)
        val urlOfFiles = Regex.escapeReplacement(files)
        out.append(start.replace(fileUrl, urlOfFiles).replace("{can}", can).replace("{path}", title))
        if (!path.isRoot) {
            val parent = urls.href(path.parent, isCollection = true) + order.query
            out.row("""<a href="${parent.escapeHTML()}">Parent directory/</a>""", null, null, " class=\"parent\"")
        }
        for (row in rows.sortedWith(order.comparator)) out.row(link(row), row.size, row.modified)
        out.append(end)
    }

    /** What the page should offer. Whether it is really possible turns out when somebody tries. */
    private val can: String
        get() = mapOf(Privilege.Bind to "add", Privilege.Unbind to "remove")
            .filterKeys { user.has(it, collection) }.values.joinToString(" ")

    private fun link(row: ListingRow): String {
        val href = urls.href(path / row.name, row.isCollection)
        val name = row.name.escapeHTML()
        return if (row.isCollection) {
            """<a class="folder" href="${(href + order.query).escapeHTML()}" title="$name">$name/</a>"""
        } else {
            """<a href="${href.escapeHTML()}" title="$name">$name</a>"""
        }
    }

    private companion object {
        /** Where the page has the relative URL of one of the [ListingFiles]. */
        val fileUrl = Regex("""(?<= (?:href|src)=")\./""")

        fun Appendable.row(link: String, size: Long?, modified: Instant?, attributes: String = "") {
            append("<tr$attributes><td class=\"link\">$link</td>")
            append("<td class=\"size\">${size?.let(::sizeText) ?: "-"}</td>")
            append("<td class=\"date\">${modified?.let(::timeElement) ?: "-"}</td></tr>\n")
        }
    }
}
