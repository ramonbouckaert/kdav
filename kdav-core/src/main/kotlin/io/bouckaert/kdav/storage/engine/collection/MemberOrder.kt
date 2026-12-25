package io.bouckaert.kdav.storage.engine.collection

import io.bouckaert.kdav.storage.Position

/** The names of a collection's members, in order. A change takes the same time however many there are. */
internal class MemberOrder(names: Iterable<String>) {
    private class Node(val name: String) {
        var previous = this
        var next = this
    }

    /** Joins the last node to the first. */
    private val ends = Node("")
    private val nodes = HashMap<String, Node>()

    init {
        for (name in names) place(name, Position.Last)
    }

    val names: List<String>
        get() = generateSequence(ends.next) { it.next }.takeWhile { it !== ends }.map { it.name }.toList()

    operator fun contains(name: String): Boolean = name in nodes

    /**
     * Moves [name] to [position], adding it if it is new. Returns false if that is relative to something that is not
     * a member, or to [name] itself.
     */
    fun place(name: String, position: Position): Boolean {
        val previous = when (position) {
            Position.First -> ends
            Position.Last -> ends.previous
            is Position.Before -> nodes[position.name]?.previous
            is Position.After -> nodes[position.name]
        }
        val isRelativeToItself = position == Position.Before(name) || position == Position.After(name)
        if (previous == null || isRelativeToItself) return false
        if (previous.name == name && previous !== ends) return true // it is there already
        remove(name)
        val node = Node(name)
        node.previous = previous
        node.next = previous.next
        previous.next.previous = node
        previous.next = node
        nodes[name] = node
        return true
    }

    /** Gives the place of [old] to [new], unless that has one already. */
    fun rename(old: String, new: String) {
        if (new !in this) place(new, Position.After(old))
        remove(old)
    }

    private fun remove(name: String) {
        val node = nodes.remove(name) ?: return
        node.previous.next = node.next
        node.next.previous = node.previous
    }
}
