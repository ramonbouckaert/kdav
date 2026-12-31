package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.awaitUntil
import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.assertFails
import io.bouckaert.kdav.fuse.client.WebDavClient
import java.io.OutputStream
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Programs use a folder while the server still sends the list. */
class SlowListsTest {
    /** What the server sends next. After an empty text, the list is complete, and after [LOST], the connection is. */
    private val parts = LinkedBlockingQueue<String>()
    private val server = FakeServer { request, output ->
        if (request.method == "PROPFIND" && request["Depth"] == "1") sendList(output)
        else true.also { output.write(FakeServer.text(answer(request.method, request.target))) }
    }
    private val client = WebDavClient(server.url, patience = Duration.ofSeconds(5))
    private val files = RemoteFiles(client)

    private fun answer(method: String, target: String) =
        if (method == "PROPFIND") FakeServer.found(target, FakeServer.COLLECTION) else FakeServer.empty(204)

    /** Returns whether the connection can still be used. */
    private fun sendList(output: OutputStream): Boolean {
        output.write(FakeServer.text("HTTP/1.1 207 Multi-Status\nTransfer-Encoding: chunked\n\n"))
        while (true) {
            val part = parts.take()
            if (part == LOST) return false
            output.write("${part.length.toString(16)}\r\n$part\r\n".toByteArray())
            if (part.isEmpty()) return true
        }
    }

    private fun send(vararg names: String) = names.forEach { parts += FakeServer.resource("/d/$it") }

    /** Asks for the folder, whose list then starts with [names]. */
    private fun list(vararg names: String): Listing {
        parts += "<multistatus xmlns=\"DAV:\">" + FakeServer.resource("/d/", FakeServer.COLLECTION)
        send(*names)
        return files.list("/d")
    }

    private fun sendEnd() {
        parts += listOf("</multistatus>", "")
    }

    /** Waits for the names of the next [count] files, and also returns the position after them. */
    private fun Listing.next(count: Int, position: Long = 0): Pair<List<String>, Long> {
        val entries = mutableListOf<Entries.Entry>()
        while (entries.size < count) entries += entriesFrom(entries.lastOrNull()?.next ?: position)
        return entries.map { it.name } to entries.last().next
    }

    private fun <T> CompletableFuture<T>.await(): T = get(10, TimeUnit.SECONDS)

    @AfterTest
    fun cleanUp() {
        files.close()
        client.close()
        server.close()
    }

    /** The parser must not wait for more than it needs, and neither may anything else on the way. */
    @Test
    fun `everything that the server has sent is there at once`() {
        val listing = list("a")
        val (first, second) = listing.next(3)
        assertEquals(listOf(".", "..", "a"), first)
        var position = second
        for (name in listOf("b", "c")) {
            send(name)
            val (found, next) = listing.next(1, position)
            assertEquals(listOf(name), found)
            position = next
        }
        sendEnd()
        assertEquals(listOf(".", "..", "a", "b", "c"), listing.allEntries().map { it.name })
        assertEquals(1, server.requests.size)
    }

    @Test
    fun `a program gets an error in place of what is lost with the connection`() {
        val listing = list("a")
        val (_, position) = listing.next(3)
        parts += LOST
        assertFails(Failure.InputOutput) { listing.entriesFrom(position) }
        assertEquals(listOf(".", "..", "a"), listing.next(3).first)
        assertEquals(1, server.requests.size, "with a new list, nobody would know where to go on")
    }

    /** Linux cannot freeze a program that waits. */
    @Test
    fun `nobody waits for the rest while the computer goes to sleep`() {
        val listing = list("a")
        val (_, position) = listing.next(3)
        val waiting = CompletableFuture.runAsync { assertFails(Failure.InputOutput) { listing.entriesFrom(position) } }
        client.pause()
        waiting.await()
        assertFails(Failure.InputOutput) { files.list("/d").entriesFrom(0) }
        assertEquals(1, server.requests.size)
    }

    @Test
    fun `the server need not send what nobody reads`() {
        val listing = list("a")
        listing.next(3)
        listing.close()
        // The connection is lost with the rest, which the server notices only when it goes on.
        awaitUntil {
            send("b")
            parts.size > 3
        }
        parts.clear()
        files.createFolder("/new")
        assertEquals(2, server.connectionCount)
    }

    /** The first program that needs one of them causes the list, and nobody has to wait for all of it. */
    @Test
    fun `a file is known as soon as it is in the list`() {
        val first = CompletableFuture.supplyAsync { files.attributes("/d/a") }
        val missing = CompletableFuture.supplyAsync { assertFails(Failure.NotFound) { files.attributes("/d/c") } }
        val listing = list("a")
        assertTrue(first.await().isFile)
        send("b")
        assertTrue(files.attributes("/d/b").isFile)
        assertFalse(missing.isDone, "it could still come")
        assertEquals(listOf(".", "..", "a", "b"), listing.next(4).first)
        sendEnd()
        missing.await()
        assertEquals(1, server.requests.size)
    }

    @Test
    fun `nobody waits for an answer in a list while the computer goes to sleep`() {
        list("a").next(3)
        val waiting = CompletableFuture.runAsync { assertFails(Failure.InputOutput) { files.attributes("/d/b") } }
        Thread.sleep(200)
        assertFalse(waiting.isDone)
        client.pause()
        waiting.await()
        assertEquals(1, server.requests.size)
    }

    /** It could take long, and nobody would hear of it if that fails. */
    @Test
    fun `a move does not wait for a list that no program reads`() {
        val question = CompletableFuture.supplyAsync { files.attributes("/d/a") }
        parts += "<multistatus xmlns=\"DAV:\">" + FakeServer.resource("/d/", FakeServer.COLLECTION)
        send("a")
        question.await()
        assertTrue(files.attributes("/d").isFolder)
        files.move("/d", "/e")
        assertEquals(listOf("PROPFIND", "MOVE"), server.requests.map { it.method })
    }

    /** Without that, the server could not find the rest, and would close the connection. */
    @Test
    fun `a folder is moved only after its list has arrived`() {
        val listing = list("a")
        listing.next(3)
        val move = CompletableFuture.runAsync { files.move("/d", "/e") }
        Thread.sleep(200)
        assertFalse(move.isDone)
        assertEquals(1, server.requests.size)
        sendEnd()
        move.await()
        assertEquals(listOf(".", "..", "a"), listing.allEntries().map { it.name })
        assertEquals("MOVE", server.requests.last().method)
    }

    private companion object {
        const val LOST = "lost"
    }
}
