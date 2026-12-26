package io.bouckaert.kdav.protocol.listing

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class ListingRowsTest {
    private val kept = Regex("""<tr data-keep=(\d+)-(\d+)>""")

    private fun rows(vararg names: String) = names.map { "<tr>$it" }

    private fun changes(old: List<String>, new: List<String>): List<String> =
        buildString { ListingRows(new).writeChangesTo(this, ListingRows(old).hashes) }
            .split("<tr").drop(1).map { "<tr$it" }

    /** What the script does. */
    private fun apply(changes: List<String>, old: List<String>): List<String> = changes.flatMap { row ->
        val (first, last) = kept.matchEntire(row)?.destructured ?: return@flatMap listOf(row)
        old.slice(first.toInt()..last.toInt())
    }

    @Test
    fun `rows that are next to each other in both lists are named together`() {
        val old = rows("a", "b", "c", "d", "e")
        assertEquals(listOf("""<tr data-keep=0-4>"""), changes(old, old))
        assertEquals(listOf("""<tr data-keep=4-4>""", """<tr data-keep=0-3>"""),
            changes(old, rows("e", "a", "b", "c", "d")))
        assertEquals(rows("x", "y"), changes(old, rows("x", "y")))
        assertEquals(emptyList(), changes(old, emptyList()))
        assertEquals(rows("a"), changes(emptyList(), rows("a")))
    }

    @Test
    fun `any changes lead to the new list`() {
        val random = Random(1)
        repeat(500) {
            val names = (0..<30).map { "<tr>$it" }
            val (old, new) = List(2) { names.shuffled(random).take(random.nextInt(30)).let { some ->
                if (random.nextBoolean()) some.sorted() else some
            } }
            assertEquals(new, apply(changes(old, new), old), "from $old")
        }
    }

    @Test
    fun `lists have the same version only if they have the same rows in the same order`() {
        val versions = listOf(rows("a", "b"), rows("b", "a"), rows("a"), rows("ab"), emptyList())
            .map { ListingRows(it).version }
        assertEquals(versions.size, versions.toSet().size)
        assertEquals(versions[0], ListingRows(rows("a", "b")).version)
        assertNotEquals("", versions.last())
    }
}
