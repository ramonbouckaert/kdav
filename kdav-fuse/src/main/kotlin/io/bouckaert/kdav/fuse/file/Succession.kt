package io.bouckaert.kdav.fuse.file

/**
 * Guesses what a program uses next, if it goes through these [names] one after the other. Programs do that in the order
 * in which they get them, or in that of the alphabet, and maybe only for one kind of file, like `*.txt`. Two that are
 * next to each other show that, or already the first of all if this [startsWithFirst].
 */
internal class Succession(names: List<String>, private val startsWithFirst: Boolean = false) {
    private val orders = listOf(names, names.sorted())
    private var last: String? = null

    /** The program uses this [name] now. Returns what may come after it, and nothing if it is not in order. */
    fun after(name: String): List<String> {
        val before = last
        last = name
        if (startsWithFirst && before == null) return orders.find { it.firstOrNull() == name }?.drop(1).orEmpty()
        val extension = extensionOf(name)
        for (order in orders) {
            for (names in listOf(order, order.filter { extensionOf(it) == extension })) {
                val index = names.indexOf(name)
                if (index > 0 && names[index - 1] == before) return names.subList(index + 1, names.size)
            }
        }
        return emptyList()
    }

    private fun extensionOf(name: String) = name.substringAfterLast('.', "")
}
