package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.awaitUntil
import io.bouckaert.kdav.fuse.client.Attributes
import java.io.IOException
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ListingTest {
    private val time = Instant.ofEpochSecond(-1, 999_999_999)
    private val dots = listOf("." to Attributes(isFolder = true), ".." to Attributes(isFolder = true))
    private val files = listOf(
        "folder" to Attributes(isFolder = true, modified = Instant.ofEpochSecond(5)),
        "é\uD83D\uDE00\n" to Attributes(size = Long.MAX_VALUE, modified = time, isExecutable = true),
        "link" to Attributes(target = "", size = 7),
        "a".repeat(255) to Attributes(),
    )

    private fun listing(names: List<Pair<String, Attributes>>) = Listing().apply {
        fill { found -> for ((name, attributes) in names) found(name, attributes) }
    }

    /** What the kernel gets from [position] on if it has room for [count], and the position after that. */
    private fun Listing.from(position: Long, count: Int): Pair<List<Pair<String, Attributes>>, Long> {
        var last = position
        val found = mutableListOf<Pair<String, Attributes>>()
        forEachFrom(position) { entry ->
            // The last one does not fit anymore, so that is the first the next time.
            if (found.size == count) return@forEachFrom false
            last = entry.next
            found.add(entry.name to entry.attributes)
        }
        return found to last
    }

    @Test
    fun `everything is there again, after the names that every folder has`() {
        assertEquals(dots + files, listing(files).from(0, 10).first)
        assertEquals(dots, listing(emptyList()).from(0, 10).first)
    }

    @Test
    fun `it can be read in parts, and again from any of them`() {
        val listing = listing(files)
        val (first, second) = listing.from(0, 3)
        val (middle, last) = listing.from(second, 2)
        val (end, after) = listing.from(last, 1)
        assertEquals(dots + files, first + middle + end)
        assertEquals(middle, listing.from(second, 2).first)
        assertEquals(emptyList<Any>(), listing.from(after, 1).first)
        assertEquals(emptyList<Any>(), listing.from(1L shl 50, 1).first, "a program can ask for anything")
    }

    /** The names take one to three bytes for each character, so that the pieces of the list end at different places. */
    @Test
    fun `a long list can be read in parts of any size`() {
        val names = (0..<5000).map { "aé€"[it % 3].toString().repeat(it % 256) + it }
        val long = listing(names.mapIndexed { index, name -> name to Attributes(size = index.toLong()) })
        assertEquals(names.size + 2, long.count)
        for (count in listOf(1, 7, 1000, names.size)) {
            var position = 0L
            val found = buildList {
                while (true) {
                    val (part, next) = long.from(position, count)
                    if (part.isEmpty()) break
                    assertTrue(next > position)
                    position = next
                    addAll(part)
                }
            }.drop(2)
            assertEquals(names, found.map { it.first })
            assertEquals(names.indices.toList(), found.map { it.second.size.toInt() })
        }
    }

    /** Linux has no such names, but the server can be another one. */
    @Test
    fun `a name can be longer than a piece of the list`() {
        val names = listOf("a", "€".repeat(30_000), "b", "c".repeat(65_535), "d".repeat(200_000), "e")
        val long = listing(names.map { it to Attributes() })
        assertEquals(names, long.from(0, 10).first.drop(2).map { it.first })
        var position = long.from(0, 2).second
        for (name in names) {
            val (part, next) = long.from(position, 1)
            assertEquals(listOf(name), part.map { it.first })
            position = next
        }
        assertEquals(emptyList<Any>(), long.from(position, 1).first)
    }

    /** These take 25 MB. In a single array, which has to be copied to grow, not even 64 would be enough. */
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

    // While it arrives

    /** Says what arrives next, from the test. An empty name is the end, and a slash stands for a lost connection. */
    private val names = LinkedBlockingQueue<String>()

    private fun arriving(listing: Listing = Listing()): Listing {
        thread(isDaemon = true) {
            listing.fill { found ->
                while (true) {
                    val name = names.take().ifEmpty { return@fill }
                    if (name == "/") throw IOException("The connection is lost")
                    found(name, Attributes())
                }
            }
        }
        return listing
    }

    /** Waits for the file with this [name], and returns the position after that. */
    private fun Listing.positionAfter(name: String): Long {
        var entries = entriesFrom(0)
        while (entries.last().name != name) entries = entriesFrom(entries.last().next)
        return entries.last().next
    }

    @Test
    fun `whoever has everything so far waits for more`() {
        val listing = arriving()
        names += "a"
        val position = listing.positionAfter("a")
        val next = CompletableFuture.supplyAsync { listing.entriesFrom(position).first().name }
        Thread.sleep(100)
        assertFalse(next.isDone)
        names += listOf("b", "")
        assertEquals("b", next.get(10, TimeUnit.SECONDS))
        assertEquals(listOf(".", "..", "a", "b"), listing.allEntries().map { it.name })
        assertEquals(emptyList(), listing.entriesFrom(listing.positionAfter("b")))
    }

    /** Each question of the kernel takes some time, so there must not be one for each file. */
    @Test
    fun `files that arrive one by one are read several at a time`() {
        val listing = arriving()
        val source = thread {
            repeat(300) {
                names += "$it"
                Thread.sleep(0, 200_000)
            }
            names += ""
        }
        var questions = 0
        var position = 0L
        while (true) {
            position = listing.entriesFrom(position).ifEmpty { break }.last().next
            questions++
        }
        source.join()
        assertEquals(302, listing.count)
        assertTrue(questions < 100, "$questions")
    }

    @Test
    fun `what has arrived is not lost if the rest is`() {
        val listing = arriving()
        names += listOf("a", "/")
        val found = mutableListOf<Listing.Entry>()
        assertFailsWith<IOException> { while (true) found += listing.entriesFrom(found.lastOrNull()?.next ?: 0) }
        assertEquals(listOf(".", "..", "a"), found.map { it.name })
        assertFailsWith<IOException> { listing.entriesFrom(found.last().next) }
    }

    /** With these names, a program would believe that there is such a folder. */
    @Test
    fun `a folder has nothing in it until the server says that it is there`() {
        val listing = arriving()
        names += "/"
        assertFailsWith<IOException> { listing.entriesFrom(0) }
        assertEquals(0, listing.count)
    }

    @Test
    fun `what a program reads long after it has arrived is not recent`() {
        var now = 0L
        val listing = Listing { now }
        listing.fill { found ->
            found("a", Attributes())
            now += Duration.ofMillis(1500).toNanos()
            found("b", Attributes())
        }
        fun recent() = listing.entriesFrom(0).filter { it.isRecent }.map { it.name }
        assertEquals(listOf(".", "..", "a", "b"), recent())
        now += Duration.ofMillis(500).toNanos()
        assertEquals(listOf("b"), recent())
        now += Duration.ofMillis(1500).toNanos()
        assertEquals(emptyList(), recent())
    }

    @Test
    fun `nothing more arrives if nobody needs it`() {
        val listing = Listing()
        var last = 0
        listing.fill { found ->
            repeat(10) {
                last = it
                if (it == 5) listing.close()
                found("$it", Attributes())
            }
        }
        assertEquals(5, last)
    }

    @Test
    fun `somebody can wait for the end, but not if the program does not`() {
        val (complete, closed) = List(2) { arriving() }
        names += "a"
        val waiting = listOf(complete, closed).map { thread { it.awaitEnd() } }
        awaitUntil { waiting.all { it.state == Thread.State.WAITING } }
        closed.close()
        awaitUntil { waiting.count { it.isAlive } == 1 }
        names += listOf("", "")
        waiting.forEach { it.join() }
    }
}
