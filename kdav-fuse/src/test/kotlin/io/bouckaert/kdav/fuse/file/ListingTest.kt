package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.awaitUntil
import io.bouckaert.kdav.fuse.client.Attributes
import java.io.IOException
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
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

    private var now = 0L

    private fun pass(milliseconds: Long) {
        now += Duration.ofMillis(milliseconds).toNanos()
    }

    private fun listing(names: List<Pair<String, Attributes>>) = Listing().apply {
        open()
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
        val found = mutableListOf<Entries.Entry>()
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
    fun `nothing more arrives if nobody needs it`() {
        val listing = Listing().apply { open() }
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
    fun `one program can stop while another one goes on`() {
        val listing = arriving().apply { repeat(2) { open() } }
        names += "a"
        listing.positionAfter("a")
        listing.close()
        names += listOf("b", "")
        assertEquals(listOf(".", "..", "a", "b"), listing.allEntries().map { it.name })
        listing.close()
        assertTrue(listing.open(), "a third one can still get it")
    }

    /** It could be a folder with a million files, for which somebody only guesses that a program needs it. */
    @Test
    fun `only so many files arrive before somebody wants them`() {
        fun large() = Listing().also { listing ->
            thread(isDaemon = true) { listing.fill { found -> repeat(3000) { found("$it", Attributes()) } } }
            awaitUntil { listing.count == Listing.MANY }
        }
        val read = large()
        val asked = large()
        val unwanted = large()
        Thread.sleep(300)
        for (listing in listOf(read, asked, unwanted)) assertEquals(Listing.MANY, listing.count)
        assertTrue(read.open())
        assertEquals(3002, read.allEntries().size)
        assertTrue(read.duration < Duration.ofMillis(300).toNanos(), "without the time when nobody wanted it")
        asked.await("2999", patience = Duration.ofSeconds(10).toNanos())
        assertNotNull(asked.find("2999"))
        assertTrue(unwanted.isNew)
        assertNull(unwanted.failure)
        awaitUntil { unwanted.failure is CancellationException }
        assertEquals(Listing.MANY, unwanted.count)
        assertFalse(unwanted.open())
    }

    // Questions about single files

    @Test
    fun `a list has the answers about all that is in it, and about the folder itself`() {
        pass(5)
        val listing = Listing { now }
        val folder = Attributes(isFolder = true, modified = time)
        listing.fill { found ->
            pass(10)
            found("", folder)
            for ((name, attributes) in files) found(name, attributes)
        }
        for ((name, attributes) in files + ("" to folder)) {
            val found = assertNotNull(listing.find(name))
            assertEquals(attributes, found.attributes)
            assertEquals(Duration.ofMillis(5).toNanos(), found.time, "when the server was asked")
        }
        assertNull(assertNotNull(listing.find("other")).attributes, "there is no such file")
        assertEquals(files.first().second, listing.lastOf("folder"))
        assertNull(listing.lastOf("other"))
    }

    /** Some datasets find a file by several names. The server then says only the one that is stored. */
    @Test
    fun `a similar name can be the same file`() {
        val listing = listing(listOf("ÄÖ ﬁ ß" to Attributes(), "a" to Attributes()))
        for (name in listOf("A\u0308Ö ﬁ ß", "äö ﬁ ß", "ÄÖ FI ß", "ÄÖ ﬁ SS", "A")) {
            assertNull(listing.find(name), name)
            assertNull(listing.lastOf(name), name)
        }
        assertNotNull(listing.find("ÄÖ ﬁ ß")?.attributes)
    }

    @Test
    fun `files with similar names are not taken for each other`() {
        val names = listOf("a", "A", "ﬁ", "fi", "FI")
        val listing = listing(names.mapIndexed { index, name -> name to Attributes(size = index.toLong()) })
        for ((index, name) in names.withIndex()) {
            assertEquals(index.toLong(), listing.find(name)?.attributes?.size, name)
        }
        assertNull(listing.find("Fi"), "nobody knows which one the server would take")
    }

    @Test
    fun `a file is found among any number of others`() {
        assertEquals("an".hashCode(), "c0".hashCode())
        val names = List(10_000) { "file $it" } + listOf("an", "c0")
        val listing = listing(names.mapIndexed { index, name -> name to Attributes(size = index.toLong()) })
        for ((index, name) in names.withIndex()) {
            assertEquals(index.toLong(), listing.find(name)?.attributes?.size, name)
        }
        for (name in listOf("file 10000", "", "bO")) assertNull(listing.find(name)?.attributes, name)
    }

    /**
     * Files can change at any time. But if everything in a long list was right only for two seconds, its start would be
     * too old when a program has all of it. The program would then have to ask for each of these files again.
     */
    @Test
    fun `a list is right until two seconds after it has arrived`() {
        val listing = Listing { now }
        fun known() = listOf("", "a", "b", "other").filter { listing.find(it) != null }
        listing.fill { found ->
            found("", Attributes(isFolder = true))
            repeat(5) {
                found("a", Attributes())
                pass(1000)
                assertEquals(listOf("", "a"), known())
            }
            found("b", Attributes())
            pass(1000)
        }
        pass(1999)
        assertEquals(listOf("", "a", "b", "other"), known())
        assertTrue(listing.isCurrent)
        pass(1)
        assertEquals(emptyList(), known())
        assertFalse(listing.isCurrent)
        assertNotNull(listing.lastOf("b"), "to guess what a program needs next, old ones are good enough")
    }

    /** Otherwise it would stop just before the end when a program has found most files, and would then be lost. */
    @Test
    fun `the rest arrives while a program asks for what is already there`() {
        val listing = Listing()
        thread(isDaemon = true) { listing.fill { found -> repeat(100_000) { found("$it", Attributes()) } } }
        listing.await("0", patience = 0)
        awaitUntil {
            assertNotNull(listing.find("0"))
            listing.isComplete
        }
    }

    /** The server does not wait, so everything is on its way for as long as that. */
    @Test
    fun `a list also gets old while nobody wants more of it`() {
        val listing = Listing { now }
        val source = thread(isDaemon = true) {
            listing.fill { found -> repeat(3000) { found("$it", Attributes()) } }
        }
        awaitUntil { source.state == Thread.State.TIMED_WAITING }
        assertEquals(Listing.MANY, listing.count)
        pass(1500)
        assertNotNull(listing.find("0"))
        source.join()
        assertTrue(listing.isComplete)
        pass(499)
        assertTrue(listing.isCurrent)
        pass(1)
        assertFalse(listing.isCurrent)
    }

    @Test
    fun `a question waits for what is still on its way`() {
        val listing = arriving()
        fun ask(name: String) = CompletableFuture.supplyAsync {
            listing.await(name, patience = 0)
            listing.find(name)
        }
        val (first, second, missing) = listOf("a", "b", "c").map(::ask)
        Thread.sleep(100)
        assertFalse(first.isDone)
        names += "a"
        assertNotNull(first.get(10, TimeUnit.SECONDS)?.attributes)
        assertFalse(second.isDone || missing.isDone)
        assertNull(listing.find("c"), "it could still come")
        names += listOf("b", "")
        assertNotNull(second.get(10, TimeUnit.SECONDS)?.attributes)
        assertNull(assertNotNull(missing.get(10, TimeUnit.SECONDS)).attributes)
    }

    @Test
    fun `a question gets no answer from what is lost`() {
        val listing = arriving()
        names += "a"
        val question = CompletableFuture.supplyAsync {
            listing.await("b", patience = 0)
            listing.find("b")
        }
        names += "/"
        assertNull(question.get(10, TimeUnit.SECONDS))
        assertNotNull(listing.find("a"), "but that is there")
    }

    /** It would be faster to ask for the file alone. */
    @Test
    fun `a question does not wait for all of a large folder`() {
        val listing = arriving()
        val patience = Duration.ofMillis(300)
        fun ask(name: String) = CompletableFuture.supplyAsync {
            val start = System.nanoTime()
            listing.await(name, patience.toNanos())
            Duration.ofNanos(System.nanoTime() - start)
        }
        val early = ask("missing")
        Thread.sleep(500)
        assertFalse(early.isDone, "the first ones take no longer than a single one")
        repeat(Listing.MANY) { names += "$it" }
        val (first, second) = listOf(early, ask("missing")).map { it.get(10, TimeUnit.SECONDS) }
        assertTrue(first < Duration.ofMillis(500) + patience, "it has already waited for longer than that: $first")
        assertTrue(second >= patience, "$second")
        assertNull(listing.find("missing"))
        assertNotNull(listing.find("5"))
    }

    // Which list a program gets

    @Test
    fun `a program can start to read a list only as long as it has enough time for that`() {
        for ((delay, left) in listOf(100L to 1000L, 1500L to 500L)) {
            val listing = Listing { now }
            pass(delay)
            listing.fill { found ->
                found("a", Attributes())
                pass(left - 1)
                assertTrue(listing.open())
                pass(1)
                assertFalse(listing.open())
                assertTrue(listing.isNew, "it makes no sense to ask again while this is on its way")
            }
            assertFalse(listing.isNew)
        }
    }

    /** Something can have been added since the server was asked. */
    @Test
    fun `a program does not get a list that was asked for long ago, even if it has just come`() {
        val listing = Listing { now }
        pass(2000)
        listing.fill { found ->
            assertTrue(listing.isNew)
            found("a", Attributes())
            assertFalse(listing.open())
        }
    }

    @Test
    fun `a program does not get a list that has failed, but nobody asks again at once`() {
        val listing = Listing { now }
        listing.fill { throw IOException("The connection is lost") }
        assertFalse(listing.open())
        assertFalse(listing.isComplete)
        assertTrue(listing.isNew)
        pass(1000)
        assertFalse(listing.isNew)
    }

    @Test
    fun `somebody can wait for the end, but not if the program does not`() {
        val (complete, closed) = List(2) { arriving().apply { open() } }
        names += "a"
        val waiting = listOf(complete, closed).map { thread { it.awaitEnd() } }
        awaitUntil { waiting.all { it.state == Thread.State.WAITING } }
        closed.close()
        awaitUntil { waiting.count { it.isAlive } == 1 }
        names += listOf("", "")
        waiting.forEach { it.join() }
    }

    /** The server can leave out a list that comes with another one. Then it is asked for alone, if anybody needs it. */
    @Test
    fun `a list is only given up if nobody waits for it`() {
        val read = Listing().apply { open() }
        val asked = Listing()
        val question = thread { asked.await("a", patience = 0) }
        awaitUntil { question.state == Thread.State.TIMED_WAITING }
        for (listing in listOf(read, asked)) assertFalse(listing.giveUp())
        read.fill { found -> found("a", Attributes()) }
        asked.fill { found -> found("a", Attributes()) }
        question.join()
        assertTrue(read.isComplete && asked.isComplete)
        assertTrue(read.giveUp(), "it is there")
        assertTrue(read.isComplete)
        val other = Listing()
        assertTrue(other.giveUp())
        assertFalse(other.isComplete)
        assertFalse(other.open())
    }
}
