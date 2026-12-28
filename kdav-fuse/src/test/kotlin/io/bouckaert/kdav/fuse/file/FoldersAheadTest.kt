package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.TestServer
import io.bouckaert.kdav.fuse.assertFails
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.time.Duration
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Each test does what the kernel does: it asks for one folder after the other. */
class FoldersAheadTest {
    private val server = TestServer()
    private val client = server.client()
    private var now = 0L
    private val folders = FoldersAhead(client) { now }
    private val way = listOf("/", "/a", "/a/b", "/a/b/c")

    init {
        server.directory.resolve("a/b/c").createDirectories()
    }

    @AfterTest
    fun cleanUp() {
        server.intercept = { null }
        client.close()
        server.close()
    }

    private fun pass(duration: Duration) {
        now += duration.toNanos()
    }

    private fun walk(way: List<String> = this.way) = way.forEach { assertTrue(folders.find(it).isFolder, it) }

    /** The paths that the server is asked for because of [action], as soon as there are [count]. */
    private fun asked(count: Int, action: () -> Unit): List<String> {
        server.requestsOf(action)
        // Those that nobody waits for can arrive after the action.
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (server.requests.size < count && System.nanoTime() < end) Thread.sleep(5)
        return server.requests.map { it.removePrefix("PROPFIND ") }.sorted()
    }

    /** Some answers come after that for the first folder. */
    private fun awaitAnswers() = Thread.sleep(500)

    @Test
    fun `all folders are asked for at the same time`() {
        assertEquals(way, asked(4) { walk() })
        val all = CyclicBarrier(way.size)
        server.intercept = {
            all.await(10, TimeUnit.SECONDS) // until the last one has arrived
            null
        }
        repeat(3) {
            pass(Duration.ofSeconds(5))
            assertEquals(way, asked(4) { walk() })
        }
    }

    /** Somebody often goes to a folder that is next to the last one, and file managers look for names in the first. */
    @Test
    fun `the first folder and the one around the last are rather listed`() {
        val listed = mutableListOf<String>()
        var refused = ""
        val folders = FoldersAhead(client, { folder -> (folder != refused).also { listed += folder } }) { now }
        for (folder in way) folders.find(folder)
        listed.clear()
        assertEquals(listOf("/", "/a/b"), asked(2) { folders.find("/") }, "the others are in these lists")
        assertEquals(listOf("/", "/a/b"), listed)
        awaitAnswers()
        pass(Duration.ofSeconds(1))
        refused = "/a/b"
        assertEquals(listOf("/", "/a/b", "/a/b/c"), asked(3) { folders.find("/") })
        awaitAnswers()
        pass(Duration.ofSeconds(1))
        refused = "/"
        assertEquals(listOf("/", "/a", "/a/b"), asked(3) { folders.find("/") })
    }

    @Test
    fun `an answer is used once, and only within a second`() {
        walk()
        assertEquals(way, asked(4) { folders.find("/") })
        awaitAnswers()
        assertEquals(emptyList(), asked(0) { folders.find("/a/b/c") })
        assertEquals(listOf("/a/b/c"), asked(1) { folders.find("/a/b/c") })
        pass(Duration.ofSeconds(1))
        assertEquals(way.drop(1), asked(3) { walk(way.drop(1)) })
    }

    @Test
    fun `the last folder that was used is the guess`() {
        server.directory.resolve("x/y").createDirectories()
        server.directory.resolve("ab").createDirectories()
        walk()
        walk(listOf("/x", "/x/y"))
        assertEquals(listOf("/", "/x", "/x/y"), asked(3) { folders.find("/") })
        assertEquals(way.drop(1), asked(3) { folders.find("/a") })
        folders.find("/ab")
        assertEquals(emptyList(), asked(0) { folders.find("/a/b") })
        folders.used("/a/b/c")
        pass(Duration.ofMinutes(10))
        assertEquals(listOf("/"), asked(1) { folders.find("/") })
    }

    @Test
    fun `files are not asked for ahead`() {
        server.directory.resolve("a/file").createFile()
        folders.find("/a")
        assertFalse(folders.find("/a/file").isFolder)
        assertEquals(listOf("/a"), asked(1) { folders.find("/a") })
    }

    @Test
    fun `an answer from before a change of ours is not used`() {
        walk()
        asked(4) { folders.find("/") }
        awaitAnswers()
        val time = FileTime.fromMillis(1_000_000_000_000)
        for (path in way.drop(1)) Files.setLastModifiedTime(server.directory.resolve(path.drop(1)), time)
        folders.changed("/a/b/file")
        assertEquals(1_000_000_000, folders.find("/a/b").modified.epochSecond)
        assertTrue(folders.find("/a").modified.epochSecond > 1_000_000_000, "nothing in it was made or deleted")
        asked(4) { folders.find("/") }
        server.directory.resolve("a").toFile().deleteRecursively()
        folders.changed("/a")
        assertFails(Failure.NotFound) { folders.find("/a/b") }
        assertEquals(listOf("/"), asked(1) { folders.find("/") })
    }

    @Test
    fun `if there is no answer, it is asked again`() {
        walk()
        server.beforeNext("PROPFIND /a/b/c") { error("The server has a problem") }
        asked(4) { folders.find("/") }
        awaitAnswers()
        assertEquals(listOf("/a/b/c"), asked(1) { walk(way.drop(1)) })
    }

    @Test
    fun `there are only so many questions at the same time`() {
        val deep = (1..40).runningFold("") { path, number -> "$path/$number" }.drop(1)
        server.directory.resolve(deep.last().drop(1)).createDirectories()
        walk(deep)
        pass(Duration.ofSeconds(2))
        assertEquals(17, asked(17) { folders.find("/") }.size)
        assertEquals(deep.size - 16, asked(deep.size - 16) { walk(deep) }.size)
    }

    @Test
    fun `only so many folders are remembered`() {
        walk()
        repeat(300) { folders.used("/x/$it") }
        assertEquals(listOf("/a"), asked(1) { folders.find("/a") })
    }
}
