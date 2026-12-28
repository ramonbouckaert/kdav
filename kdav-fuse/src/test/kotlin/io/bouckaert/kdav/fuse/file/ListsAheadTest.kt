package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.TestServer
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame

/** A program goes through folders that are next to each other, like `find` does. */
class ListsAheadTest {
    private val server = TestServer()
    private val client = server.client()
    private var now = 0L
    private val kernel = KernelView { now }
    private val lists = ListsAhead(client, kernel) { now }

    /** In the order in which the server says them, which is not that of the alphabet. */
    private val names: List<String>

    init {
        for (name in 10..40) server.directory.resolve("$name").createDirectories().resolve("in $name").createFile()
        names = names(lists.list("/"))
    }

    @AfterTest
    fun cleanUp() {
        server.intercept = { null }
        client.close()
        server.close()
    }

    private fun names(listing: Listing) = buildList {
        listing.forEachFrom(0) { name, attributes, _ ->
            if (name != "." && name != "..") add(name)
            true.also { if (name == "." || name == "..") assert(attributes.isFolder) }
        }
    }

    private fun list(index: Int) = assertEquals(listOf("in ${names[index]}"), names(lists.list("/${names[index]}")))

    /** Which of [names] the server is asked for because of [action], as soon as there are [count]. */
    private fun asked(count: Int, action: () -> Unit): List<Int> {
        server.requestsOf(action)
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (server.requests.size < count && System.nanoTime() < end) Thread.sleep(5)
        return server.requests.map { names.indexOf(it.removePrefix("PROPFIND /").trim('/')) }.sorted()
    }

    private fun awaitAnswers() = Thread.sleep(500)

    @Test
    fun `there are more questions for as long as the answers are used`() {
        assertEquals(listOf(0, 1, 2), asked(3) { list(0) })
        assertEquals(listOf(3, 4, 5), asked(3) { list(1) })
        assertEquals((6..10).toList(), asked(5) { list(2) })
        assertEquals(listOf(11), asked(1) { list(3) })
        // This is only somewhere else, and nothing is used twice.
        assertEquals(listOf(20), asked(1) { list(20) })
        assertEquals(listOf(3), asked(1) { list(3) })
    }

    @Test
    fun `it can go back`() {
        assertEquals(listOf(30), asked(1) { list(30) })
        assertEquals(listOf(27, 28, 29), asked(3) { list(29) })
        assertEquals(listOf(24, 25, 26), asked(3) { list(28) })
    }

    @Test
    fun `something else can know a list`() {
        val known = Listing()
        list(0)
        assertNotSame(known, lists.list("/${names[1]}") { known }, "This was asked for by itself")
        awaitAnswers()
        assertEquals(emptyList(), asked(0) { assertSame(known, lists.list("/x") { known }) })
    }

    @Test
    fun `an answer is used only within a second`() {
        list(0)
        asked(3) { list(1) }
        awaitAnswers()
        now += Duration.ofSeconds(1).toNanos()
        assertEquals(listOf(2, 3, 4), asked(3) { list(2) }, "only two more, because these were too early")
    }

    @Test
    fun `an answer from before a change of ours is not used`() {
        list(0)
        kernel.changed("/${names[1]}/file")
        assertEquals(1, asked(1) { list(1) }.first())
    }

    @Test
    fun `only what is too old is forgotten`() {
        asked(3) { list(0) }
        awaitAnswers()
        lists.forgetOld()
        assertEquals(listOf(3, 4, 5), asked(3) { list(1) })
        now += Duration.ofMinutes(10).toNanos()
        awaitAnswers()
        lists.forgetOld()
        assertEquals(listOf(2), asked(1) { list(2) })
    }

    @Test
    fun `if there is no answer, it is asked again`() {
        server.intercept = { if (it == "PROPFIND /${names[1]}/") 500 else null }
        asked(3) { list(0) }
        awaitAnswers()
        server.intercept = { null }
        assertEquals(1, asked(1) { list(1) }.first())
    }

    @Test
    fun `a folder is remembered for a while, if it is not large`() {
        now += Duration.ofMinutes(10).toNanos()
        assertEquals(listOf(0), asked(1) { list(0) })
        repeat(1000) { server.directory.resolve("file $it").createFile() }
        lists.list("/")
        assertEquals(listOf(0), asked(1) { list(0) })
    }

    @Test
    fun `only so many folders are remembered`() {
        for (outer in 100..163) for (inner in 1..2) server.directory.resolve("$outer/$inner").createDirectories()
        for (outer in 100..163) lists.list("/$outer")
        assertEquals(listOf(0), asked(1) { list(0) })
    }
}
