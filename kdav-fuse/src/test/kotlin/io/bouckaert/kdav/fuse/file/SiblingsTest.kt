package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.TestServer
import io.bouckaert.kdav.fuse.assertFails
import io.bouckaert.kdav.fuse.client.Attributes
import java.time.Duration
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.deleteExisting
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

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

    /** Asks for a file that nobody needs, so that the next question is the second one. */
    private fun askOnce() = assertNull(siblings.find("/d/first"))

    @Test
    fun `the second question about a small folder is answered with a list`() {
        for (name in listOf("a", "b")) directory.resolve(name).writeText(name)
        assertNull(siblings.find("/d/a"), "nobody knows how many files there are")
        siblings.counted("/d", 4)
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
        siblings.counted("/", 3)
        assertNull(siblings.find("/first"))
        assertNotNull(siblings.find("/d"))
        repeat(2) { assertNull(siblings.find("/")) }
    }

    @Test
    fun `a list is used for half a second`() {
        siblings.counted("/d", 2)
        askOnce()
        assertFails(Failure.NotFound) { siblings.find("/d/a") }
        directory.resolve("a").writeText("a")
        pass(499)
        assertFails(Failure.NotFound) { siblings.find("/d/a") }
        pass(1)
        assertNull(siblings.find("/d/a", mayAsk = false))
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
        siblings.counted("/d", 5)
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
        siblings.counted("/d", 3)
        askOnce()
        assertNotNull(siblings.find("/d/e"))
        siblings.changed("/d/e/file")
        val requests = server.requestsOf { assertNotNull(siblings.find("/d/e")) }
        assertEquals(listOf("PROPFIND /d/"), requests)
        siblings.changed("/file")
        siblings.changed("/d/file")
    }

    @Test
    fun `a large folder is not listed`() {
        siblings.counted("/d", 201)
        askOnce()
        askOnce()
        repeat(201) { directory.resolve("$it").createFile() }
        siblings.counted("/d", 2) // it has become larger since
        askOnce()
        assertNotNull(siblings.find("/d/1"))
        pass(500)
        askOnce()
        askOnce()
    }

    @Test
    fun `only so many folders are remembered`() {
        siblings.counted("/d", 2)
        repeat(64) { siblings.counted("/$it", 2) }
        askOnce()
        askOnce()
    }

    @Test
    fun `without a list, each file is asked for`() {
        siblings.counted("/d", 2)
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
        siblings.counted("/d", 3)
        askOnce()
        for (name in listOf("STRASSE", "stra\u00DFe")) assertNull(siblings.find("/d/$name"), name)
        assertFails(Failure.NotFound) { siblings.find("/d/Stras") }
        directory.resolve("Stra\u00DFe").deleteExisting()
    }
}
