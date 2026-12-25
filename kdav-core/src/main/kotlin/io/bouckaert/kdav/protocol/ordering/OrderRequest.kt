package io.bouckaert.kdav.protocol.ordering

import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.http.parseXml
import io.bouckaert.kdav.protocol.http.required
import io.bouckaert.kdav.storage.Placement
import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.xml.child
import io.bouckaert.kdav.xml.childElements
import io.bouckaert.kdav.xml.children
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.qName
import org.w3c.dom.Element

/** The body of an ORDERPATCH (RFC 3648 section 7). */
internal class OrderRequest(body: ByteArray) {
    private val root = parseXml(body, "orderpatch")
    private val requestedType = root.child(ORDERING_TYPE)?.let { it.required("href").textContent.trim() }

    /** The changes to make, in this order. */
    val placements: List<Placement> = root.children(dav("order-member")).map { member ->
        val name = member.segment().takeIf { ResourcePath.isLegal(it) } ?: badRequest()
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
        return positions.singleOrNull() ?: badRequest()
    }

    private fun Element.segment() = decodeSegment(required("segment").textContent.trim())
}
