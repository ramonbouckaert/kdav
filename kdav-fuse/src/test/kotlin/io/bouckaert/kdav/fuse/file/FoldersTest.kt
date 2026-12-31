package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.awaitUntil
import io.bouckaert.kdav.fuse.TestServer
import io.bouckaert.kdav.fuse.assertFails
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.uri
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.moveTo
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The kernel asks for one thing after the other, and not each of these questions may be a round trip. This server does
 * not know how to send more than one list in an answer, for which there is [MoreListsTest].
 */
class FoldersTest {
    @Volatile
    private var now = 0L

    /** What the server was asked for: `LIST` for a folder with all that is in it, and `FIND` for one thing alone. */
    private val requests = CopyOnWriteArrayList<String>()

    /** How long that takes, in milliseconds. */
    private var listTime = 1L
    private var findTime = 1L
    private val server = TestServer(onCall = ::receive, features = TestServer.WITHOUT_LISTS)
    private val client = server.client()
    private val kernel = KernelView { now }
    private val folders = Folders(client, kernel) { now }

    private fun receive(call: ApplicationCall) {
        val isList = call.request.headers["Depth"] == "1"
        requests += (if (isList) "LIST " else "FIND ") + call.request.uri
        now += Duration.ofMillis(if (isList) listTime else findTime).toNanos()
    }

    /** Lets so many [milliseconds] pass, but not while a list is still on its way. */
    private fun pass(milliseconds: Long) {
        server.awaitLists()
        now += Duration.ofMillis(milliseconds).toNanos()
    }

    @AfterTest
    fun cleanUp() {
        client.close()
        server.close()
    }

    private fun create(vararg paths: String) {
        for (path in paths) {
            val file = server.directory.resolve(path.removePrefix("/"))
            if (path.endsWith("/")) file.createDirectories() else file.createFile()
        }
    }

    /** What the server is asked for because of [action], as soon as there are so many [requests][count]. */
    private fun asked(count: Int = 0, action: () -> Unit): List<String> {
        requests.clear()
        action()
        awaitUntil(instead = { requests }) { requests.size >= count }
        return requests.sorted()
    }

    /** Whether there is anything at [path]. */
    private fun has(path: String) = folders.find(path).attributes != null

    /** Reads all of the folder at [path]. */
    private fun read(path: String): List<String> =
        folders.list(path).use { listing -> listing.allEntries().map { it.name } - setOf(".", "..") }

    // Questions about what is in a folder

    @Test
    fun `one list has the answers about all files in a folder`() {
        create("/d/", "/d/a", "/d/b")
        val requests = asked {
            assertTrue(has("/d/a"))
            assertTrue(has("/d/b"))
            assertFalse(has("/d/c"))
            assertTrue(has("/d"))
        }
        assertEquals(listOf("LIST /d/"), requests)
        server.directory.resolve("d/b").moveTo(server.directory.resolve("d/c"))
        pass(1990)
        assertEquals(emptyList(), asked { assertFalse(has("/d/c")) })
        pass(10)
        assertEquals(listOf("LIST /d/"), asked { assertTrue(has("/d/c")) })
    }

    /** The disk of the server can be busy, so that nothing comes for a while. */
    @Test
    fun `a list that is still on its way is not forgotten`() {
        create("/d/", "/d/a")
        val goesOn = CountDownLatch(1)
        server.intercept = {
            goesOn.await(10, TimeUnit.SECONDS)
            null
        }
        val requests = asked {
            val first = CompletableFuture.supplyAsync { has("/d/a") }
            awaitUntil { requests.isNotEmpty() }
            now += Duration.ofSeconds(5).toNanos()
            folders.forgetOld()
            val second = CompletableFuture.supplyAsync { has("/d/a") }
            goesOn.countDown()
            assertTrue(first.get() && second.get())
        }
        assertEquals(listOf("LIST /d/"), requests)
    }

    /** The server has to decide whether that is the same file. */
    @Test
    fun `a similar name is looked for alone`() {
        create("/a")
        has("/a")
        assertEquals(listOf("FIND /A"), asked { assertFalse(has("/A")) })
    }

    @Test
    fun `an error is not taken for a missing file`() {
        create("/d/", "/d/a")
        server.intercept = { if (it.startsWith("PROPFIND /d/")) 403 else null }
        assertEquals(listOf("FIND /d/a", "LIST /d/"), asked { assertFails(Failure.AccessDenied) { has("/d/a") } })
        // There is no use in asking for this list again.
        assertEquals(listOf("FIND /d/a"), asked { assertFails(Failure.AccessDenied) { has("/d/a") } })
        pass(60_000)
        assertEquals(listOf("FIND /d/a"), asked { assertFails(Failure.AccessDenied) { has("/d/a") } })
    }

    /** The kernel forgets the whole path after a second. */
    @Test
    fun `all folders on the way to the last one are asked for at the same time`() {
        create("/a/b/c/", "/a/b/c/file")
        has("/a/b/c/file")
        pass(5000)
        val requests = asked(4) {
            for (path in listOf("/", "/a", "/a/b", "/a/b/c", "/a/b/c/file")) assertTrue(has(path))
        }
        assertEquals(listOf("LIST /", "LIST /a/", "LIST /a/b/", "LIST /a/b/c/"), requests)
        pass(5000)
        assertEquals(listOf("LIST /a/b/", "LIST /a/b/c/"), asked(2) { assertTrue(has("/a/b")) }, "from there")
        pass(5000)
        assertEquals(listOf("LIST /"), asked { assertFalse(has("/other")) }, "that is somewhere else")
    }

    /** Some programs only look at the first folder from time to time. */
    @Test
    fun `nobody goes on to a folder after a long break`() {
        create("/a/b/")
        read("/a/b")
        pass(600_000)
        assertEquals(listOf("LIST /"), asked { has("/") })
    }

    // Lists that take longer than an answer about one file

    /** Has 100 files from `/d/a0` on, and has the server take that [duration] to list them, in milliseconds. */
    private fun createLarge(duration: Long) {
        create("/d/", *Array(100) { "/d/a$it" })
        findTime = 40
        listTime = 40
        has("/d")
        listTime = duration
        read("/d")
        pass(5000)
    }

    /** With one more question, a program could already be done. */
    @Test
    fun `a large folder is listed only if programs have waited long enough for single answers`() {
        createLarge(300)
        val requests = asked { repeat(50) { assertTrue(has("/d/a$it")) } }
        assertEquals(listOf("FIND /d/a0", "FIND /d/a1", "LIST /d/"), requests)
        // As long as it goes on, the next lists are worth it at once.
        val next = asked {
            repeat(100) {
                assertTrue(has("/d/a$it"))
                pass(100)
            }
        }
        assertEquals(List(4) { "LIST /d/" }, next)
    }

    /** By the time it had all of the list, nothing in there would be right anymore. */
    @Test
    fun `a program that asks now and then gets single answers from a large folder`() {
        createLarge(300)
        val requests = asked {
            repeat(10) {
                assertTrue(has("/d/a$it"))
                pass(1000)
            }
        }
        assertEquals(List(10) { "FIND /d/a$it" }, requests)
    }

    /** Otherwise every program would ask one by one from then on, for as long as it goes on. */
    @Test
    fun `a folder that was slow once is listed again after a while`() {
        createLarge(300)
        listTime = 40
        assertEquals(listOf("FIND /d/a0"), asked { assertTrue(has("/d/a0")) })
        pass(180_000)
        assertEquals(listOf("LIST /d/"), asked { assertTrue(has("/d/a0")) })
        pass(5000)
        assertEquals(listOf("LIST /d/"), asked { assertTrue(has("/d/a0")) }, "now it is known to be quick")
    }

    /** Somebody has taken the computer to another place. Lists would seem to be slow, although all answers are. */
    @Test
    fun `it is noticed soon if everything takes longer`() {
        create("/a/", "/a/file")
        repeat(20) { has("/a/file"); pass(3000) }
        findTime = 60
        listTime = 60
        repeat(2) { has("/a/file"); pass(3000) }
        assertEquals(listOf("LIST /a/"), asked { has("/a/file") })
    }

    /** Without that, `ls -l` would never end in such a folder. It can take so long only because the disk is busy. */
    @Test
    fun `even a list that takes longer than anything is right can be worth it`() {
        createLarge(3000)
        val requests = asked { repeat(100) { assertTrue(has("/d/a$it")) } }
        assertEquals(1, requests.count { it == "LIST /d/" })
        assertEquals(32, requests.count { it.startsWith("FIND") })
    }

    /** The list has these names only with a small letter, so the server has to say each time what there is. */
    @Test
    fun `lists that are of no use do not take much longer than single answers`() {
        createLarge(3000)
        val start = now
        val requests = asked { repeat(300) { assertFalse(has("/d/A${it % 100}")) } }
        assertEquals(300, requests.count { it.startsWith("FIND") })
        assertContains(requests, "LIST /d/")
        assertTrue(now - start < Duration.ofMillis(300 * 40).toNanos() * 5 / 2, "$requests")
    }

    // What a program needs next

    /** In the order in which the server lists them, which is not that of the alphabet. */
    private fun createFolders(count: Int): List<String> {
        create(*Array(count) { "/$it/" })
        return read("/")
    }

    @Test
    fun `a program that goes through folders finds the next ones there`() {
        val names = createFolders(20)
        assertEquals((0..2).map { "LIST /${names[it]}/" }.sorted(), asked(3) { read("/${names[0]}") })
        pass(100)
        assertEquals((3..9).map { "LIST /${names[it]}/" }.sorted(), asked(7) { read("/${names[1]}") })
        pass(100)
        assertEquals(listOf("LIST /${names[10]}/"), asked(1) { read("/${names[2]}") })
        // It goes somewhere else, which is not next to the last one in any order.
        val order = Succession(names)
        val other = names.drop(11).first { order.after(names[2], it) == null && order.startingWith(it).none() }
        assertEquals(listOf("LIST /$other/"), asked(1) { read("/$other") })
    }

    /** `git status` has a list of its own, and only looks at each file. */
    @Test
    fun `a program can also go through folders without listing them`() {
        create("/a/", "/b/", "/c/", "/d/", "/a/x", "/b/x", "/c/x", "/d/x")
        read("/")
        val requests = asked(4) { for (folder in "ab") assertTrue(has("/$folder/x")) }
        assertEquals("abcd".map { "LIST /$it/" }, requests)
        assertEquals(emptyList(), asked { for (folder in "cd") assertTrue(has("/$folder/x")) })
    }

    /** The list would be too old when the program gets there. */
    @Test
    fun `a slow program gets nothing ahead`() {
        val names = createFolders(5)
        read("/${names[0]}")
        pass(1500)
        assertEquals(listOf("LIST /${names[1]}/"), asked(1) { read("/${names[1]}") })
        Thread.sleep(100)
        assertEquals(1, requests.size)
    }

    // What changes

    @Test
    fun `an older list says nothing about what we have changed since`() {
        create("/d/", "/d/a", "/d/b")
        assertTrue(has("/d/a"))
        kernel.changed("/d/a")
        assertEquals(listOf("LIST /d/"), asked { assertTrue(has("/d/a")) })
        kernel.gone("/d/a")
        folders.gone("/d/a")
        assertEquals(emptyList(), asked { assertTrue(has("/d/b")) }, "nothing has happened to this one")
        assertEquals(listOf("LIST /d/"), asked { read("/d") })
        kernel.gone("/d")
        folders.gone("/d")
        assertEquals(listOf("LIST /d/"), asked { assertTrue(has("/d/b")) }, "it can be another folder now")
    }

    @Test
    fun `a new folder is empty until somebody else can have seen it`() {
        create("/d/")
        kernel.changed("/d")
        folders.created("/d")
        assertEquals(emptyList(), asked { assertFalse(has("/d/a")) })
        assertEquals(emptyList(), asked { assertEquals(emptyList(), read("/d")) })
        create("/d/a")
        pass(2000)
        assertEquals(listOf("LIST /d/"), asked { assertTrue(has("/d/a")) })
    }

    @Test
    fun `several programs get the same list, but not an old one`() {
        create("/d/")
        val first = folders.list("/d")
        assertSame(first, folders.list("/d"))
        first.allEntries()
        repeat(2) { first.close() }
        assertSame(first, folders.list("/d"))
        kernel.changed("/d/a")
        val second = folders.list("/d")
        assertNotSame(first, second)
        second.allEntries()
        pass(1000)
        assertNotSame(second, folders.list("/d"))
    }

    // What is remembered

    @Test
    fun `only the last lists are kept for a while, and only if they are small`() {
        val names = createFolders(5)
        fun isKnown(): Boolean {
            // The first two that are next to each other show whether the order is still known.
            asked { read("/${names[0]}") }
            pass(500)
            read("/${names[1]}")
            Thread.sleep(100)
            return "LIST /${names[2]}/" in requests
        }
        pass(60_000)
        folders.forgetOld()
        assertTrue(isKnown())
        pass(600_000)
        folders.forgetOld()
        assertFalse(isKnown())
    }
}
