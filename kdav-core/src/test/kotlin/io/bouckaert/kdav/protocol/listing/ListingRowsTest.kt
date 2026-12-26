package io.bouckaert.kdav.protocol.listing

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class ListingRowsTest {
    private val kept = Regex("""<tr data-keep="(\d+)-(\d+)"></tr>""")

    private fun lines(vararg names: String) = names.map { "$it\n" }

    private fun changes(old: List<String>, new: List<String>): List<String> =
        buildString { ListingRows(new).writeChangesTo(this, ListingRows(old).hashes) }.lines().dropLast(1)

    /** What the script does. */
    private fun apply(changes: List<String>, old: List<String>): List<String> = changes.flatMap { line ->
        val (first, last) = kept.matchEntire(line)?.destructured ?: return@flatMap listOf("$line\n")
        old.slice(first.toInt()..last.toInt())
    }

    @Test
    fun `rows that are next to each other in both lists are named together`() {
        val old = lines("a", "b", "c", "d", "e")
        assertEquals(listOf("""<tr data-keep="0-4"></tr>"""), changes(old, old))
        assertEquals(listOf("""<tr data-keep="4-4"></tr>""", """<tr data-keep="0-3"></tr>"""),
            changes(old, lines("e", "a", "b", "c", "d")))
        assertEquals(listOf("x", "y"), changes(old, lines("x", "y")))
        assertEquals(emptyList(), changes(old, emptyList()))
        assertEquals(listOf("a"), changes(emptyList(), lines("a")))
    }

    @Test
    fun `any changes lead to the new list`() {
        val random = Random(1)
        repeat(500) {
            val names = (0..<30).map { "$it\n" }
            val (old, new) = List(2) { names.shuffled(random).take(random.nextInt(30)).let { some ->
                if (random.nextBoolean()) some.sorted() else some
            } }
            assertEquals(new, apply(changes(old, new), old), "from $old")
        }
    }

    @Test
    fun `lists have the same version only if they have the same rows in the same order`() {
        val versions = listOf(lines("a", "b"), lines("b", "a"), lines("a"), lines("ab"), emptyList())
            .map { ListingRows(it).version }
        assertEquals(versions.size, versions.toSet().size)
        assertEquals(versions[0], ListingRows(lines("a", "b")).version)
        assertNotEquals("", versions.last())
    }
}
