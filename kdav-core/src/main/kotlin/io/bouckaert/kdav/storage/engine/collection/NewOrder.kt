package io.bouckaert.kdav.storage.engine.collection

import io.bouckaert.kdav.storage.metadata.Schema
import io.bouckaert.kdav.storage.metadata.record.RecordedOrder
import java.nio.file.attribute.FileTime

/** The [names] of a collection's members in the order they are to have, and when each member was created. */
internal class NewOrder(
    private val type: String,
    private val names: List<String>,
    private val created: Map<String, FileTime>,
) {
    /** What to record. If there is not enough room for all of the names, some can be left out. */
    fun toRecord(): RecordedOrder {
        val all = RecordedOrder(type, names)
        return if (Schema.order.hasRoomFor(all)) all else RecordedOrder(type, names.dropLast(countInOrderAnyway()))
    }

    /** How many members at the end need not be recorded, because without that they come last, oldest first. */
    private fun countInOrderAnyway(): Int {
        val byAge = compareBy<String>({ created[it] }, { it })
        return names.asReversed().zipWithNext().takeWhile { (later, earlier) -> byAge.compare(earlier, later) < 0 }
            .size + 1
    }
}
