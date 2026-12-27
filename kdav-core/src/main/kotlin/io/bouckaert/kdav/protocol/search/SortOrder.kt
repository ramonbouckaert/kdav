package io.bouckaert.kdav.protocol.search

import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.failure.unprocessable
import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.property.value.Scalar
import io.bouckaert.kdav.protocol.search.condition.isCaseless
import io.bouckaert.kdav.protocol.search.condition.property
import io.bouckaert.kdav.xml.child
import io.bouckaert.kdav.xml.children
import io.bouckaert.kdav.xml.dav
import org.w3c.dom.Element
import javax.xml.namespace.QName

/** What a sorted result is in order of (RFC 5323 section 5.6). */
internal class SortOrder(orderBy: Element) {
    private class Criterion(val property: QName, val isDescending: Boolean, val isCaseless: Boolean)

    private val criteria = orderBy.children(dav("order")).ifEmpty { badRequest() }.also {
        // A key is kept for each criterion of every result, so a short request with many criteria could ask for
        // far more memory than its size. Nobody sorts by more than a few properties.
        if (it.size > MAX_CRITERIA) unprocessable()
    }.map {
        if (it.child(dav("score")) != null) unprocessable()
        val isDescending = it.child(dav("descending")) != null
        if (isDescending && it.child(dav("ascending")) != null) badRequest()
        Criterion(it.property(), isDescending, it.isCaseless)
    }.distinctBy { it.property to it.isCaseless } // what is the same by the first is the same by any others

    /** What to [compare]. It has null for properties that are not defined. */
    fun keys(resource: Described): List<Scalar?> =
        criteria.map { resource.value(it.property)?.sortKey(it.isCaseless) }

    fun compare(some: List<Scalar?>, others: List<Scalar?>): Int {
        for (i in criteria.indices) {
            val result = compareValues(some[i], others[i]) // null comes first
            if (result != 0) return if (criteria[i].isDescending) -result else result
        }
        return 0
    }

    private companion object {
        /** More than enough to sort by, and a limit on the memory that a result takes. */
        const val MAX_CRITERIA = 100
    }
}
