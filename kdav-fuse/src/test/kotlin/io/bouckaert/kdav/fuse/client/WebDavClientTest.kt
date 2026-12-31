package io.bouckaert.kdav.fuse.client

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.TestServer
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.ExecutionException
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Whether kdav understands every request, and the client every answer. */
class WebDavClientTest {
    private val server = TestServer()
    private val client = server.client()
    private val directory = server.directory

    @AfterTest
    fun cleanUp() {
        client.close()
        server.close()
    }

    private fun bytes(text: String) = ByteBuffer.wrap(text.toByteArray())

    private fun assertRefused(status: Int, action: () -> Unit) =
        assertEquals(status, assertFailsWith<StatusException> { action() }.status)

    @Test
    fun `only a server that can change a part of a file will do`() {
        assertTrue(client.learnFeatures())
        FakeServer.always("HTTP/1.1 200 OK\nDAV: 1, 2\nDAV: 3\nContent-Length: 0\n\n").use {
            assertFalse(WebDavClient(it.url).learnFeatures())
        }
    }

    /** The server offers everything, but this must not depend on what others do with the names of kdav. */
    @Test
    fun `a vanilla client uses nothing that only kdav has`() {
        directory.resolve("a").writeText("hello ".repeat(1000))
        WebDavClient(server.url, isVanilla = true).use {
            assertTrue(it.learnFeatures())
            assertFalse(it.hasLists)
            val memory = ByteBuffer.allocate(6000)
            assertEquals(6000, it.read("/a", null, 0, memory).length)
            assertEquals(0, it.find("/a").modified.nano)
            assertEquals(0, it.write("/a", Place.End, bytes("b"), null).modified?.nano)
        }
    }

    @Test
    fun `everything is known about a file`() {
        val file = directory.resolve("a b").apply { writeText("hello") }
        val time = Instant.ofEpochSecond(1_600_000_000, 123_456_789)
        file.setLastModifiedTime(FileTime.from(time))
        val attributes = client.find("/a b")
        assertEquals(Attributes(size = 5, modified = time, etag = attributes.etag), attributes)
        assertTrue(attributes.isFile)
        assertNotNull(attributes.etag)
        client.setExecutable("/a b", true)
        assertTrue(client.find("/a b").isExecutable)
        assertTrue(Files.isExecutable(file))
        client.setExecutable("/a b", false)
        assertFalse(Files.isExecutable(file))
        assertRefused(404) { client.find("/b") }
    }

    @Test
    fun `a folder is listed with what is in it, and with itself without a name`() {
        directory.resolve("d").createDirectory().resolve("ü%").writeText("hello")
        directory.resolve("d/e").createDirectory()
        client.createLink("/d/link", "../x y")
        val found = buildMap { client.list("/d") { name, attributes -> put(name, attributes) } }
        assertEquals(setOf("", "ü%", "e", "link"), found.keys)
        assertEquals(client.find("/d"), found[""])
        assertEquals(client.find("/d/ü%"), found["ü%"], "also with its version")
        assertEquals(5, found.getValue("ü%").size)
        assertTrue(found.getValue("e").isFolder)
        assertEquals("../x y", found.getValue("link").target)
        assertEquals(6, found.getValue("link").size)
        assertFalse(found.getValue("link").isFile)
        assertEquals(listOf("", "d"), buildList { client.list("/") { name, _ -> add(name) } })
        assertTrue(client.find("/").isFolder)
    }

    @Test
    fun `any part of a file can be read`() {
        directory.resolve("a").writeText("0123456789")
        val etag = client.find("/a").etag
        val memory = ByteBuffer.allocate(6).position(2)
        val part = client.read("/a", etag, 3, memory)
        assertEquals(4, part.length)
        assertEquals(etag, part.etag)
        assertEquals("\u0000\u00003456", String(memory.array()))
        assertEquals(1, client.read("/a", etag, 9, ByteBuffer.allocate(5)).length)
        assertEquals(0, client.read("/a", etag, 10, ByteBuffer.allocate(5)).length)
        assertRefused(412) { client.read("/a", "\"other\"", 0, ByteBuffer.allocate(5)) }
        directory.resolve("empty").createFile()
        assertEquals(0, client.read("/empty", client.find("/empty").etag, 0, ByteBuffer.allocate(5)).length)
    }

    @Test
    fun `a file is written in parts`() {
        val created = client.create("/a")
        assertEquals(client.find("/a"), created)
        assertRefused(412) { client.create("/a") }
        val version = client.write("/a", Place.At(2), bytes("cd"), created.etag)
        assertEquals(client.find("/a"), Attributes(size = 4, modified = version.modified!!, etag = version.etag))
        assertRefused(412) { client.write("/a", Place.At(0), bytes("x"), created.etag) }
        client.write("/a", Place.At(0), bytes("ab"), null)
        client.write("/a", Place.End, bytes("ef"), null)
        assertEquals("abcdef", directory.resolve("a").readText())
        assertEquals(client.clear("/a").etag, client.find("/a").etag)
        assertEquals("", directory.resolve("a").readText())
        directory.resolve("a").deleteExisting()
        assertRefused(412) { client.write("/a", Place.At(0), bytes("x"), null) }
        assertRefused(412) { client.clear("/a") }
    }

    @Test
    fun `a file can be opened and read with one request`() {
        directory.resolve("a").writeText("hello world")
        val memory = ByteBuffer.allocate(5)
        val opening = client.startOpening("/a", memory).get()!!
        assertEquals(client.find("/a"), opening.attributes)
        assertEquals("hello", Charsets.UTF_8.decode(opening.content).toString())
        directory.resolve("d").createDirectory()
        for (path in listOf("/x", "/d")) assertNull(client.startOpening(path, memory).get(), path)
        // Without any of these, it is not certain what this is.
        val date = "Last-Modified: Tue, 14 Nov 2023 22:13:20 GMT"
        val headers = listOf("Content-Range: bytes 0-4/5", "ETag: \"e\"", date)
        for (missing in listOf(null) + headers) {
            val rest = (headers - missing).joinToString("\n")
            FakeServer.always("HTTP/1.1 206 Partial Content\n$rest\nContent-Length: 5\n\nhello").use {
                val answer = WebDavClient(it.url).startOpening("/a", ByteBuffer.allocate(5)).get()
                assertEquals(missing == null, answer != null, "$missing")
            }
        }
    }

    @Test
    fun `only the start of a file is kept`() {
        val content = Random(1).nextBytes(5 shl 19)
        val file = directory.resolve("a").apply { writeBytes(content) }
        val version = client.shorten("/a", 5L shl 18, client.find("/a").etag!!)
        assertEquals(client.find("/a").etag, version.etag)
        assertContentEquals(content.copyOf(5 shl 18), file.readBytes())
        assertRefused(412) { client.shorten("/a", 1, "\"other\"") }
    }

    /** Another computer can change it while it is on its way. */
    @Test
    fun `the start of a file is not mixed with another version`() {
        val file = directory.resolve("a").apply { writeBytes(ByteArray(3 shl 20) { 1 }) }
        val etag = client.find("/a").etag!!
        var reads = 0
        server.intercept = {
            if (it == "GET /a" && ++reads == 2) file.writeText("new")
            null
        }
        assertFailsWith<Exception> { client.shorten("/a", 2L shl 20, etag) }
        assertEquals("new", file.readText())
    }

    @Test
    fun `the start of a file has to be all there`() {
        FakeServer.always("HTTP/1.1 206 Partial Content\nContent-Range: bytes 0-4/5\nContent-Length: 5\n\nhello").use {
            assertFailsWith<IOException> { WebDavClient(it.url).shorten("/a", 6, "\"a\"") }
        }
    }

    @Test
    fun `a server does not have to say what time it is`() {
        FakeServer.always("HTTP/1.1 201 Created\nContent-Length: 0\n\n").use {
            val start = Instant.now().truncatedTo(ChronoUnit.SECONDS)
            assertTrue(WebDavClient(it.url).create("/a").modified >= start)
        }
    }

    @Test
    fun `the time of a file can be set`() {
        val file = directory.resolve("a").createFile()
        for (time in listOf(Instant.ofEpochSecond(1_000_000_000, 123_456_789), Instant.EPOCH)) {
            val version = client.setModified("/a", time)
            assertEquals(time, version.modified)
            assertEquals(time, file.getLastModifiedTime().toInstant())
            val attributes = client.find("/a")
            assertEquals(time to version.etag, attributes.modified to attributes.etag)
        }
        directory.resolve("d").createDirectory()
        assertRefused(403) { client.setModified("/d", Instant.now()) }
    }

    /** This is what kdav says before the client has asked what it can do, and other servers always. */
    @Test
    fun `a server that does not know exact times gets and tells seconds`() {
        val file = directory.resolve("a").createFile()
        val client = WebDavClient(server.url)
        val time = Instant.ofEpochSecond(1_000_000_000)
        assertEquals(time, client.setModified("/a", time.plusNanos(123_456_789)).modified)
        assertEquals(time, file.getLastModifiedTime().toInstant())
        file.setLastModifiedTime(FileTime.from(time.plusNanos(5)))
        assertEquals(time, client.find("/a").modified)
        client.list("/") { name, attributes -> if (name == "a") assertEquals(time, attributes.modified) }
        assertEquals(0, client.create("/b").modified.nano)
    }

    /** SabreDAV can change a part of a file too, but has nothing else of kdav. */
    @Test
    fun `another server gets nothing that only kdav knows`() = FakeServer.answering {
        when (it.method) {
            "OPTIONS" -> FakeServer.empty(200, "DAV: 1, 3, extended-mkcol, sabredav-partialupdate, 2")
            "PROPFIND" -> FakeServer.found(it.target)
            else -> FakeServer.empty(204, "ETag: \"e\"")
        }
    }.use {
        val client = WebDavClient(it.url)
        assertTrue(client.learnFeatures())
        client.create("/a")
        val time = Instant.ofEpochSecond(1_000_000_000, 5)
        val version = client.write("/a", Place.End, bytes("hello"), etag = "\"e\"", modified = time)
        assertNull(version.modified, "The server has not said that the file has that time")
        client.setModified("/a", time)
        client.find("/a")
        client.list("/") { _, _ -> }
        client.deleteFolder("/d", time)
        val methods = listOf("OPTIONS", "PUT", "PATCH", "PROPPATCH", "PROPFIND", "PROPFIND", "DELETE")
        assertEquals(methods, it.requests.map { request -> request.method })
        for (request in it.requests) {
            assertFalse("X-KDAV" in request.head, request.head)
            assertFalse("bouckaert.io" in request.body, request.body)
        }
    }

    /** It keeps any property that it does not know, and says that all is well. */
    @Test
    fun `a server can be replaced by one that does not know exact times`() {
        val date = "Sun, 09 Sep 2001 01:46:40 GMT"
        val time = Instant.ofEpochSecond(1_000_000_000, 5)
        FakeServer.answering {
            when (it.method) {
                "OPTIONS" -> FakeServer.empty(200, "DAV: 1, <https://bouckaert.io/kdav/modified>")
                "PROPFIND" -> FakeServer.found("/a", "<getlastmodified>$date</getlastmodified>")
                else -> FakeServer.empty(204, "Last-Modified: $date", "ETag: \"e\"")
            }
        }.use {
            val client = WebDavClient(it.url)
            client.learnFeatures()
            assertEquals(time.minusNanos(5), client.find("/a").modified)
            assertContains(it.requests.last().body, "tag:bouckaert.io,2026:kdav")
            assertEquals(time.minusNanos(5), client.setModified("/a", time, "\"e\"").modified)
            val (exact, coarse) = it.requests.takeLast(2)
            assertContains(exact.body, "2001-09-09T01:46:40.000000005Z")
            assertContains(coarse.body, "<lastmodified>1000000000</lastmodified>")
            assertEquals("\"e\"", coarse["If-Match"])
            // From then on, it is not tried again.
            client.setModified("/a", time)
            client.find("/a")
            assertEquals(listOf("PROPPATCH /a", "PROPFIND /a"), it.requests.takeLast(2).map(Any::toString))
            assertFalse("tag:bouckaert.io,2026:kdav" in it.requests.last().body)
        }
    }

    @Test
    fun `folders are made and deleted, but only if nothing has changed`() {
        client.createFolder("/d")
        assertTrue(client.find("/d").isFolder)
        assertRefused(405) { client.createFolder("/d") }
        assertRefused(409) { client.createFolder("/x/y") }
        assertRefused(400) { client.delete("/d") }
        val modified = client.find("/d").modified
        assertRefused(412) { client.deleteFolder("/d", modified.minusNanos(1)) }
        client.deleteFolder("/d", modified)
        assertFalse(directory.resolve("d").exists())
    }

    @Test
    fun `a move replaces only the file that it should`() {
        directory.resolve("a").writeText("a")
        directory.resolve("b").writeText("b")
        assertRefused(412) { client.move("/a", "/b", isFolder = false) }
        assertRefused(412) { client.move("/a", "/b", isFolder = false, replaced = client.find("/a").etag) }
        client.move("/a", "/b", isFolder = false, replaced = client.find("/b").etag)
        assertEquals("a", directory.resolve("b").readText())
        directory.resolve("d").createDirectory()
        client.move("/d", "/é e", isFolder = true)
        client.move("/b", "/é e/b", isFolder = false)
        assertEquals("a", directory.resolve("é e/b").readText())
    }

    @Test
    fun `links are what they were made`() {
        assertTrue(client.createLink("/link", "a/../b c"))
        assertEquals("a/../b c", client.find("/link").target)
        assertFalse(client.createLink("/other", "/etc/passwd"))
        client.delete("/link")
        assertRefused(404) { client.find("/link") }
    }

    @Test
    fun `the room on the server is known`() {
        val quota = assertNotNull(client.quota())
        assertTrue(quota.available > 0)
        assertNotEquals(0, quota.used)
        FakeServer.always(FakeServer.found("/", "<quota-available-bytes>5</quota-available-bytes>")).use {
            val unused = assertNotNull(WebDavClient(it.url).quota())
            assertEquals(5L to 0L, unused.available to unused.used)
        }
        assertEquals(quota.available > 0, assertNotNull(client.startQuota().get()).available > 0)
        FakeServer.always(FakeServer.found("/", "")).use { assertNull(WebDavClient(it.url).startQuota().get()) }
        FakeServer.always("HTTP/1.1 500 Internal Server Error\nContent-Length: 0\n\n").use {
            assertFailsWith<ExecutionException> { WebDavClient(it.url).startQuota().get() }
        }
    }

    @Test
    fun `a file in advance is the same`() {
        directory.resolve("a").writeText("hello")
        val memory = ByteBuffer.allocateDirect(10)
        val fetch = client.startReading("/a", null, 0, memory)
        assertEquals(5, fetch.await()?.length)
        assertEquals("hello", Charsets.UTF_8.decode(memory.limit(5)).toString())
        assertNull(client.startReading("/b", null, 0, memory).await())
        server.close()
        assertNull(client.startReading("/a", null, 0, memory).await())
    }
}
