package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.TestServer
import io.bouckaert.kdav.fuse.assertFails
import io.bouckaert.kdav.fuse.client.Attributes
import java.time.Duration
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.deleteExisting
import kotlin.io.path.writeText
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SiblingsTest {
    private val server = TestServer()
    private val client = server.client()
    private var now = 0L
    private val kernel = KernelView { now }
    private val siblings = Siblings(client, kernel) { now }
    private val directory = server.directory.resolve("d").createDirectories()

    @AfterTest
    fun cleanUp() {
        server.intercept = { null }
        client.close()
        server.close()
    }

    private fun pass(milliseconds: Long) {
        now += Duration.ofMillis(milliseconds).toNanos()
    }

    private fun listing(count: Int, time: Long = now) = Listing(kernel.change, time).apply {
        repeat(count) { add("listed $it", Attributes(size = 7)) }
    }

    /** The kernel got a list with so many files, but too long ago to use it. */
    private fun counted(folder: String, count: Int) =
        siblings.listed(folder, listing(count, now - Duration.ofSeconds(1).toNanos()))

    /** Asks for a file that nobody needs, so that the next question is the second one. */
    private fun askOnce() = assertNull(siblings.find("/d/first"))

    @Test
    fun `the second question about a small folder is answered with a list`() {
        for (name in listOf("a", "b")) directory.resolve(name).writeText(name)
        assertNull(siblings.find("/d/a"), "nobody knows how many files there are")
        counted("/d", 4)
        val requests = server.requestsOf {
            assertNull(siblings.find("/d/a"))
            assertEquals(client.find("/d/b"), siblings.find("/d/b"))
            assertEquals(client.find("/d/a"), siblings.find("/d/a"))
            assertFails(Failure.NotFound) { siblings.find("/d/x") }
        }
        assertEquals(1, requests.count { it == "PROPFIND /d/" })
    }

    /** The root is in no folder, and must not be looked for among its own files. */
    @Test
    fun `the root is always asked for`() {
        counted("/", 3)
        assertNull(siblings.find("/first"))
        assertNotNull(siblings.find("/d"))
        repeat(2) { assertNull(siblings.find("/")) }
    }

    @Test
    fun `a list is used for half a second`() {
        counted("/d", 2)
        askOnce()
        assertFails(Failure.NotFound) { siblings.find("/d/a") }
        directory.resolve("a").writeText("a")
        pass(499)
        assertFails(Failure.NotFound) { siblings.find("/d/a") }
        pass(1)
        assertEquals(1, siblings.find("/d/a")?.size)
        // Somebody who asks only now and then gets no list.
        pass(1000)
        askOnce()
        pass(1000)
        askOnce()
    }

    @Test
    fun `what we have changed is not known anymore`() {
        for (name in listOf("a", "b", "c")) directory.resolve(name).createFile()
        counted("/d", 5)
        askOnce()
        assertNotNull(siblings.find("/d/a"))
        kernel.changed("/d/a")
        kernel.gone("/d/b")
        kernel.changed("/d/new", Attributes())
        for (name in listOf("a", "b", "new")) assertNull(siblings.find("/d/$name"), name)
        assertNotNull(siblings.find("/d/c"))
    }

    @Test
    fun `a new folder is empty`() {
        val requests = server.requestsOf {
            siblings.created("/d")
            assertFails(Failure.NotFound) { siblings.find("/d/a") }
            assertFails(Failure.NotFound) { siblings.find("/d/b") }
        }
        assertEquals(emptyList(), requests)
        siblings.changed("/d")
        askOnce()
        askOnce()
    }

    /** If something in a folder is made or deleted, that also changes when the folder itself was modified. */
    @Test
    fun `a change in a folder makes the list with that folder old`() {
        directory.resolve("e").createDirectories()
        counted("/d", 3)
        askOnce()
        assertNotNull(siblings.find("/d/e"))
        siblings.changed("/d/e/file")
        val requests = server.requestsOf { assertNotNull(siblings.find("/d/e")) }
        assertEquals(listOf("PROPFIND /d/"), requests)
        siblings.changed("/file")
        siblings.changed("/d/file")
    }

    /** The server answers a question about one file after so many milliseconds. */
    private fun ask(name: String, milliseconds: Long = 50): Attributes? =
        siblings.find("/d/$name") ?: siblings.timed {
            pass(milliseconds)
            Attributes(size = 7)
        }.let { null }

    @Test
    fun `a larger folder is listed after more questions`() {
        repeat(401) { directory.resolve("$it").createFile() }
        counted("/d", 401)
        repeat(3) { assertNull(ask("$it"), "$it") }
        assertNotNull(ask("3"))
        // The program goes on like that, so there is no need to find it out again.
        for (index in 4..100) assertNotNull(ask("$index"))
        pass(500)
        assertEquals(listOf("PROPFIND /d/"), server.requestsOf { assertNotNull(ask("101")) })
        pass(1000)
        assertNull(ask("102"), "This may be another program")
    }

    @Test
    fun `a folder can become larger`() {
        repeat(401) { directory.resolve("$it").createFile() }
        counted("/d", 2)
        askOnce()
        assertNotNull(siblings.find("/d/1"))
        pass(500)
        assertNull(ask("2"))
        repeat(20_000 - 400) { directory.resolve("new $it").createFile() }
        counted("/d", 2)
        assertNotNull(siblings.find("/d/1"), "This list was too long, but it is there")
        pass(500)
        repeat(200) { assertNull(ask("1", milliseconds = 0)) }
    }

    /** With each file, it does something that takes longer than to ask for it. A list would be too old soon. */
    @Test
    fun `a program that does more than to ask gets no list of a larger folder`() {
        repeat(401) { directory.resolve("$it").createFile() }
        counted("/d", 401)
        repeat(20) {
            assertNull(ask("$it"))
            pass(100)
        }
        // This is noticed soon if it becomes faster.
        assertNotNull((1..8).firstNotNullOfOrNull { ask("$it") })
    }

    @Test
    fun `a list that took long is used for as long again`() {
        for (name in listOf("a", "b")) directory.resolve(name).createFile()
        for ((duration, use) in listOf(100L to 400L, 700L to 700L, 5000L to 2000L)) {
            pass(1000)
            counted("/d", 4)
            askOnce()
            server.beforeNext("PROPFIND /d/") { pass(duration) }
            assertNotNull(siblings.find("/d/a"))
            pass(use - 1)
            assertEquals(emptyList(), server.requestsOf { assertNotNull(siblings.find("/d/b")) }, "$duration")
            pass(1)
            assertEquals(1, server.requestsOf { siblings.find("/d/b") }.size, "$duration")
        }
    }

    /** It asks for them again if a program may not execute them, or if that needs more than a second. */
    @Test
    fun `what the kernel has just got with a list is not asked for again`() {
        val listing = listing(300).apply {
            add("folder", Attributes(isFolder = true))
            add("link", Attributes(target = "", size = 3))
        }
        listing.duration = Duration.ofMillis(300).toNanos()
        siblings.listed("/d", listing)
        pass(599)
        val requests = server.requestsOf {
            for (index in 0..<300) assertEquals(Attributes(size = 7), siblings.find("/d/listed $index"))
            assertEquals(true, siblings.find("/d/folder")?.isFolder)
            assertFails(Failure.NotFound) { siblings.find("/d/x") }
        }
        assertEquals(emptyList(), requests)
        // It does not say where a link leads, and has no ETags.
        assertNull(siblings.find("/d/link"))
        kernel.changed("/d/listed 1")
        assertNull(siblings.find("/d/listed 1"))
        siblings.forget("/d/listed 2")
        assertFails(Failure.NotFound) { siblings.find("/d/listed 2") }
    }

    @Test
    fun `a version is only in a list that was asked for by itself`() {
        directory.resolve("listed 1").createFile()
        siblings.listed("/d", listing(5))
        assertNull(siblings.find("/d/listed 1", withETag = true))
        assertEquals(client.find("/d/listed 1"), siblings.find("/d/listed 1", withETag = true))
    }

    @Test
    fun `only so many folders are remembered`() {
        counted("/d", 2)
        repeat(256) { counted("/x$it", 2) }
        askOnce()
        askOnce()
    }

    @Test
    fun `a small folder can be asked for before anybody needs it`() {
        directory.resolve("a").createFile()
        assertFalse(siblings.askAhead("/d"), "nobody knows how many files there are")
        counted("/d", 201)
        assertFalse(siblings.askAhead("/d"))
        counted("/d", 200)
        val requests = server.requestsOf {
            repeat(2) { assertTrue(siblings.askAhead("/d")) }
            assertNotNull(siblings.find("/d/a", withETag = true)?.etag)
            assertFails(Failure.NotFound) { siblings.find("/d/x") }
        }
        assertEquals(listOf("PROPFIND /d/"), requests)
        pass(1000)
        askOnce()
        // A list for the kernel has no ETags.
        siblings.listed("/d", listing(1))
        assertEquals(1, server.requestsOf { siblings.askAhead("/d").also { siblings.find("/d/a") } }.size)
    }

    @Test
    fun `a list that nobody needs is not kept`() {
        counted("/d", 2)
        siblings.askAhead("/d")
        Thread.sleep(500) // until it is there
        pass(500)
        assertNull(siblings.listing("/d"))
        askOnce()
        siblings.created("/new")
        pass(500)
        assertNull(siblings.listing("/new"))
    }

    /** It cannot be compressed much. */
    private fun longName() = Random.nextBytes(120).toHexString()

    /** File managers look for `.Trash` there, and most programs never list it. */
    @Test
    fun `the first folder is tried`() {
        assertTrue(siblings.askAhead("/"))
        assertEquals(true, siblings.find("/d")?.isFolder)
        assertFails(Failure.NotFound) { siblings.find("/.Trash") }
        for (status in listOf(500, null)) {
            pass(1000)
            // It has become too large since, or the server has a problem.
            if (status == null) repeat(1500) { server.directory.resolve(longName()).createFile() }
            server.intercept = { status }
            assertTrue(siblings.askAhead("/"))
            assertNull(siblings.find("/d"))
            server.intercept = { null }
            pass(1000)
            assertFalse(siblings.askAhead("/"), "$status")
            pass(Duration.ofMinutes(10).toMillis())
        }
    }

    private fun namesIn(listing: Listing?): Set<String>? = listing?.let {
        buildSet { it.forEachFrom(0) { name, _, _ -> true.also { add(name) } } }
    }

    /** Somebody goes from a folder to the one that it is in, which has just been asked for. */
    @Test
    fun `the kernel gets a list that is there already, but only once`() {
        directory.resolve("a").createFile()
        assertNull(siblings.listing("/d"))
        counted("/d", 2)
        assertNull(siblings.listing("/d"))
        siblings.askAhead("/d")
        val listing = assertNotNull(siblings.listing("/d"))
        assertEquals(setOf(".", "..", "a"), namesIn(listing))
        siblings.listed("/d", listing)
        assertNotNull(siblings.find("/d/a", withETag = true), "It still has the ETags")
        assertNull(siblings.listing("/d"))
        pass(500)
        siblings.askAhead("/d")
        kernel.changed("/d/b")
        assertNull(siblings.listing("/d"))
        pass(500)
        siblings.askAhead("/d")
        siblings.listed("/d", listing(1))
        assertNull(siblings.listing("/d"), "The kernel has a newer one")
        pass(500)
        server.intercept = { 500 }
        siblings.askAhead("/d")
        assertNull(siblings.listing("/d"))
    }

    @Test
    fun `only a list that is too old is forgotten`() {
        directory.resolve("a").writeText("a")
        counted("/d", 2)
        askOnce()
        assertNotNull(siblings.find("/d/a"))
        siblings.forgetOld()
        assertEquals(emptyList(), server.requestsOf { assertNotNull(siblings.find("/d/a")) })
        pass(500)
        siblings.forgetOld()
        assertEquals(listOf("PROPFIND /d/"), server.requestsOf { assertNotNull(siblings.find("/d/a")) })
    }

    @Test
    fun `without a list, each file is asked for`() {
        counted("/d", 2)
        server.intercept = { 500 }
        askOnce()
        askOnce()
        server.intercept = { null }
        val requests = server.requestsOf { askOnce() }
        assertEquals(emptyList(), requests)
    }

    /** Some datasets find a file by several names. The server then says only the one that is stored. */
    @Test
    fun `a similar name can be the same file`() {
        directory.resolve("Stra\u00DFe").createFile()
        counted("/d", 3)
        askOnce()
        for (name in listOf("STRASSE", "stra\u00DFe")) assertNull(siblings.find("/d/$name"), name)
        assertFails(Failure.NotFound) { siblings.find("/d/Stras") }
        directory.resolve("Stra\u00DFe").deleteExisting()
    }
}
