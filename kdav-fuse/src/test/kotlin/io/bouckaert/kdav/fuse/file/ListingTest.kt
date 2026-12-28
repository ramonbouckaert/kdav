package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes
import java.nio.file.Path
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ListingTest {
    private val time = Instant.ofEpochSecond(-1, 999_999_999)
    private val files = listOf(
        "folder" to Attributes(isFolder = true, modified = Instant.ofEpochSecond(5)),
        "é\uD83D\uDE00\n" to Attributes(size = Long.MAX_VALUE, modified = time, isExecutable = true),
        "link" to Attributes(target = "", size = 7),
        "a".repeat(255) to Attributes(),
    )
    private val listing = Listing().apply { files.forEach { (name, attributes) -> add(name, attributes) } }

    private fun from(
        position: Long,
        count: Int,
        listing: Listing = this.listing,
    ): Pair<List<Pair<String, Attributes>>, Long> {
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

    /** The names take one to three bytes for each character, so that the pieces of the list end at different places. */
    @Test
    fun `a long list can be read in parts of any size`() {
        val names = (0..<5000).map { "aé€"[it % 3].toString().repeat(it % 256) + it }
        val long = Listing()
        names.forEachIndexed { index, name -> long.add(name, Attributes(size = index.toLong())) }
        assertEquals(names.size, long.count)
        for (count in listOf(1, 7, 1000, names.size)) {
            var position = 0L
            val found = buildList {
                while (true) {
                    val (part, next) = from(position, count, long)
                    if (part.isEmpty()) break
                    assertTrue(next > position)
                    position = next
                    addAll(part)
                }
            }
            assertEquals(names, found.map { it.first })
            assertEquals(names.indices.toList(), found.map { it.second.size.toInt() })
        }
    }

    /** Linux has no such names, but the server can be another one. */
    @Test
    fun `a name can be longer than a piece of the list`() {
        val names = listOf("a", "€".repeat(21_845), "b", "c".repeat(65_535), "d".repeat(65_535), "e")
        val long = Listing().apply { names.forEach { add(it, Attributes()) } }
        assertEquals(names, from(0, 10, long).first.map { it.first })
        var position = 0L
        for (name in names) {
            val (part, next) = from(position, 1, long)
            assertEquals(listOf(name), part.map { it.first })
            position = next
        }
        assertEquals(emptyList(), from(position, 1, long).first)
    }

    /** These take 22 MB. In a single array, which has to be copied to grow, not even 64 would be enough. */
    @Test
    fun `a list takes little more memory than what is in it`() {
        val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        val process = ProcessBuilder(
            java, "-XX:+UseSerialGC", "-Xmx32m", "-cp", System.getProperty("java.class.path"),
            "io.bouckaert.kdav.fuse.file.LargeListingKt",
        ).redirectErrorStream(true).start()
        assertEquals("400000 files with 79999800000 bytes", process.inputReader().readText().trim())
        assertEquals(0, process.waitFor())
    }
}
