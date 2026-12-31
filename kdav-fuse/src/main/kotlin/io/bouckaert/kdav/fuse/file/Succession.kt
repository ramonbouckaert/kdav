package io.bouckaert.kdav.fuse.file

/**
 * The orders in which programs go through these [names]: as they get them, as in the alphabet, or as file managers show
 * them. They can start at either end, and can leave out all but one kind of file, like `*.txt`.
 */
internal class Succession(names: List<String>) {
    private class Order(val names: List<String>) {
        val places = names.withIndex().associate { (place, name) -> name to place }
    }

    /** What is on both sides of a name, the nearest first. */
    private class Place(val behind: Sequence<String>, val ahead: Sequence<String>)

    /** Most programs need only the first of these. */
    private val orders = listOf(
        lazy { Order(names) },
        lazy { Order(names.sorted()) },
        lazy { Order(names.map { keyOf(it) to it }.sortedBy { it.first }.map { it.second }) },
    )

    /** What comes next if a program used [last] and then [name]. Null if they are not next to each other. */
    fun after(last: String, name: String): Sequence<String>? {
        val extension = extensionOf(name)
        val places = (placesOf(name) { true } + placesOf(name) { extensionOf(it) == extension })
            .filter { it.behind.firstOrNull() == last }
        // If it is at the end of one order, it can still be on the way in another.
        return (places.find { it.ahead.any() } ?: places.firstOrNull())?.ahead
    }

    /** What comes next if a program starts with [name]. That is nothing if it is not at either end. */
    fun startingWith(name: String): Sequence<String> =
        placesOf(name) { true }.find { it.behind.none() }?.ahead.orEmpty()

    /** Where [name] is in each order and direction, if only those that are [isIncluded] count. */
    private fun placesOf(name: String, isIncluded: (String) -> Boolean): Sequence<Place> =
        orders.asSequence().flatMap {
            val order = it.value
            val place = order.places[name] ?: return@flatMap emptySequence()
            val before = order.names.subList(0, place).asReversed().asSequence().filter(isIncluded)
            val after = order.names.subList(place + 1, order.names.size).asSequence().filter(isIncluded)
            sequenceOf(Place(before, after), Place(after, before))
        }

    private fun extensionOf(name: String) = name.substringAfterLast('.', "")

    /** In the order of these, names are about like file managers show them: 2 comes before 10, and a before B. */
    private fun keyOf(name: String) = name.lowercase().replace(NUMBER) { it.value.padStart(NUMBER_LENGTH, '0') }

    private companion object {
        val NUMBER = Regex("[0-9]+")
        const val NUMBER_LENGTH = 20
    }
}
