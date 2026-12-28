package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

class ListingTest {
    private val time = Instant.ofEpochSecond(-1, 999_999_999)
    private val files = listOf(
        "folder" to Attributes(isFolder = true, modified = Instant.ofEpochSecond(5)),
        "é\uD83D\uDE00\n" to Attributes(size = Long.MAX_VALUE, modified = time, isExecutable = true),
        "link" to Attributes(target = "", size = 7),
        "a".repeat(255) to Attributes(),
    )
    private val listing = Listing().apply { files.forEach { (name, attributes) -> add(name, attributes) } }

    private fun from(position: Long, count: Int): Pair<List<Pair<String, Attributes>>, Long> {
        var last = position
        val found = mutableListOf<Pair<String, Attributes>>()
        listing.forEachFrom(position) { name, attributes, next ->
            // The last one does not fit anymore, so that is the first the next time.
            if (found.size == count) return@forEachFrom false
            last = next
            found.add(name to attributes)
        }
        return found to last
    }

    @Test
    fun `everything is there again`() = assertEquals(files, from(0, 10).first)

    @Test
    fun `it can be read in parts, and again from any of them`() {
        val (first, second) = from(0, 1)
        val (middle, last) = from(second, 2)
        assertEquals(files, first + middle + from(last, 1).first)
        assertEquals(middle, from(second, 2).first)
        assertEquals(emptyList(), from(from(last, 1).second, 1).first)
    }
}
