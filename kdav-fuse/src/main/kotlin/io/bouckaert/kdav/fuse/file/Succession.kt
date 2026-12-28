package io.bouckaert.kdav.fuse.file

/**
 * Guesses what a program uses next, if it goes through these [names] one after the other. Programs do that in the order
 * in which they get them, or in that of the alphabet, and maybe only for one kind of file, like `*.txt`. Two that are
 * next to each other show that, or already the first of all if this [startsWithFirst]. If this [goesBack] too, it can
 * also be from the last one to the first, like GNOME Files when it counts what is in the folders that it shows.
 */
internal class Succession(
    names: List<String>,
    private val startsWithFirst: Boolean = false,
    goesBack: Boolean = false,
) {
    private val orders = listOf(names, names.sorted()).let {
        if (goesBack) it + (it + listOf(names.sortedBy(::shown))).map { order -> order.asReversed() } else it
    }
    private var last: String? = null

    /** The program uses this [name] now. Returns what may come after it, and nothing if it is not in order. */
    fun after(name: String): List<String> {
        val before = last
        last = name
        if (startsWithFirst && before == null) {
            return orders.take(FORWARD).find { it.firstOrNull() == name }?.drop(1).orEmpty()
        }
        val extension = extensionOf(name)
        for (order in orders) {
            for (names in listOf(order, order.filter { extensionOf(it) == extension })) {
                val index = names.indexOf(name)
                val isLast = index == names.lastIndex
                if (index > 0 && names[index - 1] == before && !isLast) return names.subList(index + 1, names.size)
            }
        }
        return emptyList()
    }

    private fun extensionOf(name: String) = name.substringAfterLast('.', "")

    /** Names in the order of these are about how file managers show them: 2 comes before 10, and a before B. */
    private fun shown(name: String) = name.lowercase().replace(NUMBER) { it.value.padStart(NUMBER_LENGTH, '0') }

    private companion object {
        /** So many of the orders are not from the last one to the first. */
        const val FORWARD = 2
        val NUMBER = Regex("[0-9]+")
        const val NUMBER_LENGTH = 20
    }
}
