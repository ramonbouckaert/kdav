package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.awaitUntil
import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.TestServer
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.ktor.server.request.uri
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** If the server can send several lists with one answer, there are far fewer requests than in [FoldersTest]. */
class MoreListsTest {
    @Volatile
    private var now = 0L
    private val requests = CopyOnWriteArrayList<String>()
    private val server = TestServer(
        onCall = { call ->
            requests += (if (call.request.headers["Depth"] == "1") "LIST " else "FIND ") + call.request.uri
            now += Duration.ofMillis(1).toNanos()
        },
    )
    private val client = server.client()
    private val kernel = KernelView { now }
    private val folders = Folders(client, kernel) { now }

    @AfterTest
    fun cleanUp() {
        client.close()
        server.close()
    }

    private fun pass(milliseconds: Long) {
        server.awaitLists()
        now += Duration.ofMillis(milliseconds).toNanos()
    }

    private fun create(vararg paths: String) {
        for (path in paths) {
            val file = server.directory.resolve(path.removePrefix("/"))
            if (path.endsWith("/")) file.createDirectories() else file.createFile()
        }
    }

    /** What the server is asked for because of [action], also if nobody waits for it. */
    private fun asked(action: () -> Unit): List<String> {
        requests.clear()
        action()
        server.awaitLists()
        return requests.toList()
    }

    private fun has(path: String) = folders.find(path).attributes != null

    private fun read(path: String): List<String> =
        folders.list(path).use { listing -> listing.allEntries().map { it.name } - setOf(".", "..") }

    /** Reads a folder and then everything in it, like `find`. Returns how many files and folders there are. */
    private fun readAll(path: String): Int {
        val listing = folders.list(path)
        val entries = listing.use { it.allEntries() }.filter { it.name !in setOf(".", "..") }
        return entries.size + entries.filter { it.attributes.isFolder }
            .sumOf { readAll(if (path == "/") "/${it.name}" else "$path/${it.name}") }
    }

    // The way to a folder

    @Test
    fun `the whole way to the last folder is one request`() {
        create("/a/b/c/", "/a/b/c/file", "/a/other", "/x")
        has("/a/b/c/file")
        pass(5000)
        val requests = asked {
            for (path in listOf("/", "/a", "/a/b", "/a/b/c", "/a/b/c/file")) assertTrue(has(path), path)
            // The program can also go somewhere else.
            for (path in listOf("/x", "/a/other")) assertTrue(has(path), path)
            assertFalse(has("/a/y"))
        }
        assertEquals(listOf("LIST /a/b/c/"), requests)
    }

    @Test
    fun `the way also says how much room there is`() {
        create("/a/b/")
        assertNull(folders.askWay(), "nobody has used a folder yet")
        has("/a/b")
        pass(1)
        read("/a/b")
        pass(5000)
        val requests = asked {
            val quota = QuotaAhead(client, kernel) { now }
            quota.askAhead(folders.askWay())
            assertTrue(assertNotNull(quota.find()).available > 0)
            has("/")
        }
        assertEquals(listOf("LIST /a/b/"), requests)
        pass(1500)
        assertNull(folders.askWay(), "it is too old")
    }

    @Test
    fun `what is on the way is not used after two seconds or after a change`() {
        create("/a/b/", "/a/b/file")
        has("/a/b/file")
        pass(5000)
        has("/")
        pass(1500)
        assertEquals(emptyList(), asked { has("/a") })
        kernel.changed("/a/new")
        assertEquals(1, asked { has("/a") }.size)
        pass(2000)
        assertEquals(1, asked { has("/a") }.size)
    }

    // From folder to folder

    @Test
    fun `a program that goes through many folders needs few requests`() {
        create(*Array(40) { "/d/${it + 10}/file" }.flatMap { listOf(it.removeSuffix("file"), it) }.toTypedArray())
        val requests = asked { for (name in read("/d")) assertEquals(listOf("file"), read("/d/$name")) }
        assertTrue(requests.size <= 10, "$requests")
    }

    @Test
    fun `a program that goes through everything needs few requests`() {
        for (a in 1..5) for (b in 1..5) create("/d/$a/$b/x/", "/d/$a/$b/file", "/d/$a/$b/x/file")
        create("/d/empty/")
        val requests = asked { assertEquals(6 + 25 * 4, readAll("/d")) }
        assertTrue(requests.size <= 10, "$requests")
    }

    /** With each step, all that is in the next folders would otherwise be sent once more. */
    @Test
    fun `nobody asks again for what is on its way`() {
        for (a in 1..5) for (b in 1..5) create("/d/$a/$b/x/")
        val lists = AtomicInteger()
        server.beforeList = {
            lists.incrementAndGet()
            Thread.sleep(10) // slower than the program
        }
        asked { assertEquals(5 + 25 * 2, readAll("/d")) }
        // There are 56 folders, and those with a number are first listed without what is in them. How many more there are
        // depends on the order, but it would be more than 90 if everything was sent once more.
        assertTrue(lists.get() < 90, "$lists")
    }

    /** Like `git status`, which has a list of its own. */
    @Test
    fun `a program can also go through everything without reading the folders`() {
        for (a in 1..5) for (b in 1..5) create("/d/$a/$b/", "/d/$a/$b/file")
        val outer = read("/d")
        val requests = asked {
            for (a in outer) for (b in read("/d/$a")) assertTrue(has("/d/$a/$b/file"))
        }
        assertTrue(requests.size <= 10, "$requests")
    }

    /** File managers count what is in each folder. They do not need what is in those. */
    @Test
    fun `nobody asks for what is deeper if a program does not go there`() {
        for (a in 1..5) create("/d/$a/x/y/")
        for (name in read("/d")) read("/d/$name")
        server.awaitLists()
        assertEquals(listOf("LIST /d/1/x/"), asked { read("/d/1/x") })
    }

    @Test
    fun `a slow program asks only for what it needs`() {
        for (a in 1..3) create("/d/$a/")
        val names = read("/d")
        for (name in names) {
            pass(3000)
            assertTrue(asked { read("/d/$name") }.size <= 1)
        }
    }

    // What does not fit

    @Test
    fun `a program gets a list that did not fit with a request of its own`() {
        create("/d/a/", "/d/b/", "/d/c/")
        repeat(1100) { create("/d/b/$it") }
        val names = read("/d")
        val requests = asked { for (name in names) assertEquals(if (name == "b") 1100 else 0, read("/d/$name").size) }
        assertTrue(requests.size <= 4, "$requests")
        pass(5000)
        assertEquals(listOf("LIST /d/b/"), asked { assertEquals(1100, read("/d/b").size) })
    }

    /** The others would come only when somebody has read all of the first one. */
    @Test
    fun `nobody waits for a large folder in which nobody is interested`() {
        create("/d/e/", "/d/e/file", "/x")
        repeat(3000) { create("/d/$it") }
        has("/d/e/file")
        pass(5000)
        assertTrue(has("/x"))
        folders.list("/d").close()
        pass(5000)
        val start = System.nanoTime()
        assertTrue(has("/d/e/file"))
        assertTrue(has("/x"))
        assertTrue(System.nanoTime() - start < Duration.ofSeconds(5).toNanos())
    }

    @Test
    fun `what comes with a large folder is asked for separately`() {
        create("/d/", "/x")
        repeat(1100) { create("/d/$it") }
        read("/d")
        pass(5000)
        requests.clear()
        assertTrue(has("/"))
        assertTrue(has("/x"))
        awaitUntil { requests.size >= 2 }
        assertEquals(listOf("LIST /", "LIST /d/"), requests.sorted())
        now += Duration.ofSeconds(5).toNanos() // or the large one would wait until somebody wants the rest
    }

    @Test
    fun `if the first folder is gone, the others are there nevertheless`() {
        create("/d/a/", "/d/b/", "/d/b/file", "/d/c/")
        val names = read("/d")
        server.beforeNext("PROPFIND /d/${names[0]}/") {
            server.directory.resolve("d/${names[0]}").toFile().deleteRecursively()
        }
        runCatching { read("/d/${names[0]}") }
        for (name in names.drop(1)) assertEquals(if (name == "b") listOf("file") else emptyList(), read("/d/$name"))
    }

    // What changes

    /** The lists that are still on their way are from before the change. */
    @Test
    fun `an older list says nothing about what we have changed since`() {
        create("/d/a/", "/d/b/", "/d/c/")
        val names = read("/d")
        for (name in names.take(2)) read("/d/$name")
        server.awaitLists()
        val last = names.last()
        create("/d/$last/new")
        assertEquals(emptyList(), read("/d/$last"))
        kernel.changed("/d/$last/new")
        assertEquals(listOf("new"), read("/d/$last"))
    }

    /** It ignores what it does not know, and sends only the first list. */
    @Test
    fun `an older server is noticed`() = FakeServer.answering {
        if (it.method == "OPTIONS") FakeServer.empty(200, "DAV: 1, <https://bouckaert.io/kdav/lists>")
        else FakeServer.multiStatus(FakeServer.resource(it.target, FakeServer.COLLECTION))
    }.use {
        val client = WebDavClient(it.url).apply { learnFeatures() }
        val folders = Folders(client, kernel) { now }
        folders.list("/a/b").close()
        server.awaitLists()
        assertTrue(client.hasLists, "it was not asked for other lists")
        folders.find("/a/b")
        pass(5000)
        folders.find("/")
        server.awaitLists()
        assertFalse(client.hasLists)
        assertTrue(folders.find("/a/b").attributes?.isFolder == true)
    }
}
