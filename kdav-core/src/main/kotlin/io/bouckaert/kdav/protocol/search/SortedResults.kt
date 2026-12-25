package io.bouckaert.kdav.protocol.search

import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.property.value.Scalar
import io.bouckaert.kdav.storage.ResourcePath
import java.util.PriorityQueue

/** Keeps the first [size] of any number of resources, in this [order]. */
internal class SortedResults(private val order: SortOrder, private val size: Int) {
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
