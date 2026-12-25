package io.bouckaert.kdav.protocol.listing

import io.ktor.http.Parameters

/** The [query] is empty if the page was opened without one. Links to other collections repeat it. */
internal class ListingOrder private constructor(val comparator: Comparator<ListingRow>, val query: String) {
    companion object {
        private val byName = compareBy<ListingRow, String>(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { it.name }

        /** By the names that Apache and nginx use for them too. */
        private val columns = mapOf("N" to byName, "S" to compareBy { it.size }, "M" to compareBy { it.modified })

        /** Collections come first. Without a column that exists, the newest come first. */
        fun of(parameters: Parameters): ListingOrder {
            val column = parameters["C"]?.takeIf { it in columns }
            val isDescending = column == null || parameters["O"] == "D"
            val ascending = columns.getValue(column ?: "M")
            val comparator = compareByDescending<ListingRow> { it.isCollection }
                .then(if (isDescending) ascending.reversed() else ascending)
                .then(byName)
            val query = if (column == null) "" else "?C=$column&O=${if (isDescending) "D" else "A"}"
            return ListingOrder(comparator, query)
        }
    }
}
