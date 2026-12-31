package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.awaitUntil
import io.bouckaert.kdav.compression.Coding
import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.TestServer
import io.bouckaert.kdav.fuse.assertFails
import io.bouckaert.kdav.fuse.client.Attributes
import io.bouckaert.kdav.fuse.client.PausedException
import io.bouckaert.kdav.fuse.client.Place
import io.bouckaert.kdav.fuse.client.StatusException
import io.bouckaert.kdav.fuse.client.WebDavClient
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.io.path.appendText
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.moveTo
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Programs on this computer use files that others change. The tests do that in the directory of the server. It must not
 * matter which [codings] the client knows.
 */
abstract class RemoteFilesTest(codings: List<Coding>) {
    private val server = TestServer()
    private val client = server.client(codings)
    private val blocks = Blocks(4)
    private var now = 0L
    private val files = RemoteFiles(client, KernelView { now }, blocks) { now }
    private val directory = server.directory
    private val a = directory.resolve("a")

    @AfterTest
    fun cleanUp() {
        server.intercept = { null }
        files.close()
        client.close()
        server.close()
    }

    /** Lets so many [milliseconds] pass. A list that is still on its way would seem to take that long. */
    private fun pass(milliseconds: Long) {
        server.awaitLists()
        now += Duration.ofMillis(milliseconds).toNanos()
    }

    /** Looks at the file first, like the kernel does if that was more than a second ago. */
    private fun open(
        path: String,
        isWritable: Boolean = false,
        isAppending: Boolean = false,
        clears: Boolean = false,
    ): Handle {
        look(path)
        return files.open(path, isWritable, isAppending, clears)
    }

    private fun look(path: String): Attributes {
        pass(2000)
        return files.attributes(path)
    }

    private fun create(path: String, isExclusive: Boolean = false, clears: Boolean = false) =
        files.create(path, isExecutable = false, isExclusive, isWritable = true, clears = clears)

    private fun Handle.read(offset: Long, size: Int): String {
        val memory = ByteBuffer.allocate(size)
        return String(memory.array(), 0, read(memory, offset), Charsets.ISO_8859_1)
    }

    private fun Handle.write(text: String, offset: Long) = write(ByteBuffer.wrap(text.toByteArray()), Place.At(offset))
    private fun Handle.append(text: String) = write(ByteBuffer.wrap(text.toByteArray()), Place.End)

    /** Replaces the file like most programs do, so that it is another one afterwards. */
    private fun replace(text: String) {
        val new = directory.resolve("new").apply { writeText(text) }
        new.moveTo(a, overwrite = true)
    }

    // Writing

    @Test
    fun `what is written in order is sent together`() {
        val file = create("/a")
        val requests = server.requestsOf {
            repeat(1000) { file.write("0123456789", it * 10L) }
            files.close(file)
        }
        assertEquals(listOf("PATCH /a"), requests)
        assertEquals("0123456789".repeat(1000), a.readText())
    }

    @Test
    fun `what is written anywhere else is sent on its own`() {
        val file = create("/a")
        file.write("aaaa", 0)
        file.write("b", 1)
        file.write("c", 6)
        file.append("d")
        file.append("e")
        file.write("f", 0)
        assertEquals(4, server.requests.count { it == "PATCH /a" })
        file.file.flush()
        assertEquals("fbaa\u0000\u0000cde", a.readText())
        files.close(file)
    }

    @Test
    fun `any amount can be written, also without blocks`() {
        val content = Random(1).nextBytes(5 shl 20)
        val taken = List(4) { blocks.take() }
        for (name in listOf("few", "many")) {
            val file = create("/$name")
            var offset = 0
            // The kernel never sends more than a block, but another one might.
            for (size in listOf(3 shl 19, 1 shl 20, 1, 100_000, 65536, 5 shl 18)) {
                file.write(ByteBuffer.wrap(content, offset, size).slice(), Place.At(offset.toLong()))
                offset += size
            }
            files.close(file)
            assertContentEquals(content.copyOf(offset), directory.resolve(name).readBytes())
            taken.forEach { if (name == "few") blocks.giveBack(it!!) }
        }
        assertNotNull(List(4) { blocks.take() }.last(), "All blocks must have been given back")
    }

    @Test
    fun `others see what was written after a second at most`() {
        val file = create("/a")
        file.write("hello", 0)
        assertEquals("", a.readText())
        val start = System.nanoTime()
        while (a.readText() != "hello") {
            check(System.nanoTime() - start < 5e9)
            Thread.sleep(20)
        }
        files.close(file)
    }

    @Test
    fun `everybody here sees at once what was written`() {
        val writer = create("/a")
        writer.write("hello", 0)
        assertEquals(5, look("/a").size)
        val reader = files.open("/a", isWritable = false)
        writer.write("HELLO", 0)
        assertEquals("HELLO", reader.read(0, 10))
        writer.write(" world", 5)
        assertEquals("HELLO world", reader.read(0, 20))
        assertEquals("HELLO world", writer.read(0, 20))
        writer.write("!", 11)
        assertEquals(12, files.list("/").allEntries().last { it.name == "a" }.attributes.size)
        files.close(reader)
        files.close(writer)
    }

    @Test
    fun `several computers can add to the same file`() {
        a.writeText("1\n")
        val file = open("/a", isWritable = true, isAppending = true)
        assertTrue(file.isDirect)
        a.appendText("2\n")
        file.append("3\n")
        file.file.flush()
        a.appendText("4\n")
        file.append("5\n")
        files.close(file)
        assertEquals("1\n2\n3\n4\n5\n", a.readText())
    }

    @Test
    fun `a file is written even if somebody else has changed it`() {
        a.writeText("0123456789")
        val file = open("/a", isWritable = true)
        a.writeText("abcdefghijkl")
        file.write("XY", 2)
        files.close(file)
        assertEquals("abXYefghijkl", a.readText())
    }

    @Test
    fun `a program is told that something is lost, but only once`() {
        val file = create("/a")
        server.intercept = { if (it == "PATCH /a") 507 else null }
        file.write("hello", 0)
        // This has other things to do than to tell somebody else.
        look("/a")
        assertFails(Failure.NoSpace) { file.file.flush() }
        file.file.flush()
        file.write("hello", 0)
        look("/a")
        assertFails(Failure.NoSpace) { file.write("hello", 5) }
        assertFails(Failure.NoSpace) { file.write(ByteBuffer.allocate(Blocks.SIZE), Place.At(0)) }
        file.write("hello", 0)
        assertFails(Failure.NoSpace) { files.close(file) }
        server.intercept = { null }
        assertEquals("", a.readText())
        assertNotNull(blocks.take())
    }

    @Test
    fun `a file that was deleted does not come back`() {
        val file = create("/a")
        a.deleteExisting()
        file.write("hello", 0)
        assertFails(Failure.Stale) { files.close(file) }
        assertFalse(a.exists())
    }

    @Test
    fun `everything is sent before the end`() {
        create("/a").write("hello", 0)
        files.close()
        assertEquals("hello", a.readText())
    }

    // Writing while this computer goes to sleep

    @Test
    fun `what was written is sent after sleeping`() {
        val file = create("/a")
        file.write("hello", 0)
        client.pause()
        val requests = server.requestsOf {
            file.write(" world", 5)
            // Whoever needs what is on the server must not get what was there before.
            assertFailsWith<PausedException> { files.attributes("/a") }
            assertFailsWith<PausedException> { file.read(0, 10) }
            assertFailsWith<PausedException> { file.file.resize(3) }
            assertFailsWith<PausedException> { files.setModified("/a", Instant.EPOCH) }
            Thread.sleep(1500) // until it would have been sent
        }
        assertEquals(emptyList(), requests)
        client.resume()
        awaitUntil { a.readText() == "hello world" }
        file.write("!", 11)
        files.close(file)
        assertEquals("hello world!", a.readText())
    }

    @Test
    fun `only so much can be written before sleeping`() {
        val content = Random(1).nextBytes(Blocks.SIZE)
        val file = create("/a")
        client.pause()
        file.write(ByteBuffer.wrap(content), Place.At(0))
        assertFails(Failure.InputOutput) { file.write("more", content.size.toLong()) }
        client.resume()
        files.close(file)
        assertContentEquals(content, a.readBytes())
    }

    /** It hears that this is lost, so it may do the same again, and other programs can write something else. */
    @Test
    fun `nothing comes later from a file that a program has closed before sleeping`() {
        val file = create("/a")
        file.write("lost", 0)
        client.pause()
        assertFails(Failure.InputOutput) { files.close(file) }
        files.settle()
        client.resume()
        val other = open("/a", isWritable = true)
        other.write("new", 0)
        files.close(other)
        Thread.sleep(1500)
        assertEquals("new", a.readText())
        assertNotNull(List(4) { blocks.take() }.last(), "All blocks must have been given back")
    }

    /** Nobody knows whether the server has done it, because its answer is lost. It may not even have got all of it. */
    @Test
    fun `what is being sent when the computer goes to sleep is sent again if that does no harm`() {
        a.writeText("0123456789")
        val file = open("/a", isWritable = true)
        file.write("ab", 2)
        server.beforeNext("PATCH /a") { client.pause() }
        assertFailsWith<PausedException> { file.file.settle() }
        client.resume()
        file.file.flush()
        assertEquals("01ab456789", a.readText())

        file.append("end")
        server.beforeNext("PATCH /a") { client.pause() }
        val requests = server.requestsOf {
            val e = assertFailsWith<IOException> { file.file.flush() }
            assertFalse(e is PausedException, "The program has to know that this may be lost")
            client.resume()
            files.close(file)
        }
        assertEquals(listOf("PATCH /a"), requests, "It could be there twice")
    }

    // Reading

    @Test
    fun `a program can go on to read after a long time`() {
        a.writeText("hello")
        val file = open("/a")
        now += Duration.ofMinutes(2).toNanos()
        assertFalse(files.forgetOld(), "there were no blocks")
        assertEquals("hello", file.read(0, 10))
        files.close(file)
    }

    @Test
    fun `a large file is read in few requests`() {
        val content = Random(1).nextBytes((5 shl 20) + 1000)
        a.writeBytes(content)
        val file = open("/a")
        val memory = ByteBuffer.allocate(128 shl 10)
        val requests = server.requestsOf {
            for (offset in content.indices step memory.capacity()) {
                val count = file.read(memory.clear(), offset.toLong())
                assertEquals(minOf(memory.capacity(), content.size - offset), count)
                assertContentEquals(content.copyOfRange(offset, offset + count), memory.array().copyOf(count))
            }
        }
        assertTrue(requests.size < 12, "$requests")
        // There are only four, and this gives all of them back.
        files.close(file)
        assertNotNull(List(4) { blocks.take() }.last())
    }

    /** The kernel can also send several reads of one program at the same time. */
    @Test
    fun `reading in any order gives the same`() {
        val content = Random(1).nextBytes(4 shl 20)
        a.writeBytes(content)
        val handles = List(2) { open("/a") }
        val wrong = ConcurrentLinkedQueue<String>()
        val threads = List(6) { index ->
            thread {
                val random = Random(index)
                repeat(100) { number ->
                    val size = random.nextInt(1, 300_000)
                    // Mostly in order, but partly not, and partly after the end.
                    val end = content.size
                    val offset = if (number % 10 < 7) number * 100_000 % end else random.nextInt(end + 5)
                    val expected = content.copyOfRange(minOf(offset, end), minOf(offset + size, end))
                    val memory = ByteBuffer.allocate(size)
                    val count = handles[index % 2].read(memory, offset.toLong())
                    if (!memory.array().copyOf(count).contentEquals(expected)) wrong += "$size at $offset"
                }
            }
        }
        threads.forEach { it.join() }
        assertEquals(emptyList(), wrong.toList())
        handles.forEach(files::close)
        assertNotNull(List(4) { blocks.take() }.last(), "All blocks must have been given back")
    }

    @Test
    fun `reads at the same time go on with the same new version`() {
        a.writeText("one\n")
        val file = open("/a")
        assertEquals("one\n", file.read(0, 100))
        a.appendText("two\n")
        // Both ask for the old version before either of them knows that there is another.
        val both = CyclicBarrier(2)
        val count = AtomicInteger()
        server.intercept = {
            if (it == "GET /a" && count.getAndIncrement() < 2) both.await(10, TimeUnit.SECONDS)
            null
        }
        val results = ConcurrentLinkedQueue<String>()
        List(2) { thread { results += file.read(4, 100) } }.forEach { it.join() }
        assertEquals(listOf("two\n", "two\n"), results.toList())
        files.close(file)
    }

    @Test
    fun `a program gets one version of a file or an error`() {
        a.writeText("0123456789")
        val file = open("/a")
        assertEquals("01234", file.read(0, 5))
        replace("abcdefghij")
        assertFails(Failure.Stale) { file.read(5, 5) }
        assertFails(Failure.Stale) { file.read(0, 5) }
        files.close(file)
        val next = open("/a")
        assertFalse(next.keepsCache)
        assertEquals("abcdefghij", next.read(0, 10))
        a.deleteExisting()
        assertFails(Failure.NotFound) { next.read(0, 5) }
        files.close(next)
    }

    @Test
    fun `a file that only gets longer is read on`() {
        a.writeText("one\n")
        val file = open("/a")
        assertEquals("one\n", file.read(0, 100))
        a.appendText("two\n")
        assertEquals("two\n", file.read(4, 100))
        a.appendText("three\n")
        assertEquals("", file.read(100, 100))
        assertEquals("two\nthree\n", file.read(4, 100))
        // This one is longer too, but it starts with something else.
        replace("another file that is longer")
        assertFails(Failure.Stale) { file.read(14, 100) }
        files.close(file)
    }

    @Test
    fun `a file that has become shorter is not read on`() {
        a.writeText("0123456789")
        val file = open("/a")
        assertEquals("01234567", file.read(0, 8))
        a.writeText("0123")
        assertFails(Failure.Stale) { file.read(8, 5) }
        files.close(file)
    }

    @Test
    fun `whoever starts again gets the new version`() {
        a.writeText("old")
        val file = open("/a")
        val unread = open("/a")
        assertEquals("old", file.read(0, 100))
        replace("another")
        // Otherwise the kernel would cut it off after three bytes.
        assertFails(Failure.Stale) { unread.read(0, 100) }
        look("/a")
        assertEquals("another", unread.read(0, 100))
        assertEquals("another", file.read(0, 100))
        files.close(file)
        files.close(unread)
    }

    @Test
    fun `what was read ahead is of the same version`() {
        val content = ByteArray(3 shl 20) { 'a'.code.toByte() }
        a.writeBytes(content)
        val file = open("/a")
        for (offset in 0L..<(1L shl 20) step (1 shl 18)) assertEquals("a".repeat(1 shl 18), file.read(offset, 1 shl 18))
        a.writeBytes(ByteArray(3 shl 20) { 'b'.code.toByte() })
        // Some of this has already arrived.
        val text = StringBuilder()
        assertFails(Failure.Stale) {
            for (offset in (1L shl 20)..<(3L shl 20) step (1 shl 18)) text.append(file.read(offset, 1 shl 18))
        }
        assertFalse('b' in text)
        files.close(file)
    }

    @Test
    fun `a program that can write gets what there is`() {
        a.writeText("0123456789")
        val file = open("/a", isWritable = true)
        assertEquals("01234", file.read(0, 5))
        a.writeText("abcdefghij")
        assertEquals("fghij", file.read(5, 100))
        assertEquals("", file.read(100, 5))
        file.write("X", 0)
        assertEquals("Xbcdefghij", file.read(0, 100))
        files.close(file)
    }

    @Test
    fun `a program can follow a file that changes all the time`() {
        a.writeText("0")
        val file = open("/a")
        assertEquals("0", file.read(0, 10))
        server.intercept = { request -> null.also { if (request == "GET /a") a.appendText("0") } }
        // The first request says that there is another version. The second one gets that, whichever it is by then.
        val requests = server.requestsOf { assertEquals("00", file.read(1, 10)) }
        assertEquals(listOf("GET /a", "GET /a"), requests)
        // This does not come next, so it takes one more request, and then there is always another version again.
        assertFails(Failure.Stale) { file.read(5, 10) }
        server.intercept = { if (it == "GET /a") 500 else null }
        assertFails(Failure.InputOutput) { file.read(5, 10) }
        files.close(file)
    }

    /** The server may have changed it when the question arrives, but the answer to us is still on its way. */
    @Test
    fun `a program can read a file while another one changes it`() {
        val content = "hello".repeat(100_000)
        a.writeText(content)
        val reader = open("/a")
        assertEquals("hello", reader.read(0, 5))
        val writer = files.open("/a", isWritable = true)
        var changer: Thread? = null
        server.beforeNext("GET /a") {
            changer = thread {
                writer.write("jelly", 0)
                writer.file.flush()
            }
            while (a.readText().startsWith("hello")) Thread.sleep(1)
        }
        assertEquals(content.substring(400_000, 400_010), reader.read(400_000, 10))
        assertNotNull(changer).join()
        for (file in listOf(reader, writer)) files.close(file)
    }

    // Opening

    @Test
    fun `the kernel keeps what it has for as long as the file is the same`() {
        fun isKept(): Boolean {
            val file = open("/a")
            files.close(file)
            return file.keepsCache
        }
        a.writeText("one")
        val first = open("/a", isWritable = true)
        assertFalse(first.keepsCache)
        assertTrue(isKept())
        first.write("two", 0)
        assertTrue(isKept(), "The kernel has seen this change")
        Thread.sleep(50) // Otherwise the next version can have the same time.
        a.writeText("six")
        first.write("t", 0)
        assertFalse(isKept(), "It has not seen this one")
        assertTrue(isKept())
        a.writeText("ten")
        first.read(0, 3)
        assertFalse(isKept())
        files.close(first)
    }

    /** Lists can be too old. If the rest of the file is from another version, the program would get an error. */
    @Test
    fun `if the kernel has only a part of a file, the server is asked whether that is still right`() {
        fun openNow() = files.open("/a", isWritable = false)
        for (text in listOf("", "0123456789")) {
            replace(text)
            val first = open("/a")
            assertEquals(text.take(5), first.read(0, 5))
            files.close(first)
            look("/a")
            replace("abcdefghijk")
            pass(100) // The same program would not ask twice.
            assertFails(Failure.Stale) { openNow() } // and then the kernel does this:
            files.attributes("/a")
            val next = openNow()
            assertFalse(next.keepsCache)
            assertEquals("abcdefghijk", next.read(0, 11))
            files.close(next)
        }
        // Now it has all.
        look("/a")
        pass(100)
        val requests = server.requestsOf { files.close(openNow()) }
        assertEquals(emptyList(), requests)
    }

    @Test
    fun `the kernel must not give an older version to a new program, or the other way around`() {
        a.writeText("one")
        val old = open("/a")
        old.read(0, 1)
        replace("two")
        val new = open("/a")
        assertTrue(new.isDirect)
        assertFalse(new.keepsCache)
        files.close(old)
        val next = open("/a")
        assertFalse(next.isDirect)
        assertFalse(next.keepsCache)
    }

    @Test
    fun `only files can be opened`() {
        directory.resolve("d").createDirectory()
        files.createLink("/link", "d")
        assertFails(Failure.IsFolder) { open("/d") }
        assertFails(Failure.TooManyLinks) { open("/link") }
        assertFails(Failure.Stale) { files.open("/x", isWritable = false) } // then the kernel sees that it is not there
        assertFails(Failure.Stale) { files.open("/x", isWritable = true, clears = true) }
    }

    @Test
    fun `an existing file is not created again`() {
        a.writeText("hello")
        assertFails(Failure.Exists) { create("/a", isExclusive = true) }
        look("/a")
        assertEquals("hello", create("/a").read(0, 10))
        assertEquals("", create("/a", clears = true).read(0, 10))
        assertEquals("", a.readText())
        assertFails(Failure.NotFound) { create("/x/y") }
        val script = files.create("/b", isExecutable = true, isExclusive = false, isWritable = true)
        assertTrue(look("/b").isExecutable)
        assertTrue(Files.isExecutable(directory.resolve("b")))
        files.close(script)
    }

    /** A disk would never give an error and create the file nevertheless. */
    @Test
    fun `a new program can be used even if the server does not let it be executable`() {
        files.createFolder("/d")
        server.intercept = { if (it.startsWith("PROPPATCH")) 403 else null }
        val script = files.create("/d/b", isExecutable = true, isExclusive = true, isWritable = true)
        assertFalse(files.attributes("/d/b").isExecutable)
        script.write("hello", 0)
        files.close(script)
        assertEquals("hello", directory.resolve("d/b").readText())
        assertFails(Failure.AccessDenied) { files.setExecutable("/d/b", true) }
    }

    @Test
    fun `a new program is there even if the connection is lost before it is executable`() {
        files.createFolder("/d")
        server.beforeNext("PROPPATCH") { client.pause() }
        assertFailsWith<PausedException> {
            files.create("/d/b", isExecutable = true, isExclusive = true, isWritable = true)
        }
        client.resume()
        assertTrue(files.attributes("/d/b").isFile)
    }

    // Other changes

    @Test
    fun `a file can have any size`() {
        a.writeText("0123456789")
        val reader = open("/a")
        assertEquals("0123456789", reader.read(0, 100))
        files.resize("/a", 4)
        assertEquals("0123", a.readText())
        files.resize("/a", 4)
        files.resize("/a", 6)
        assertEquals("0123\u0000\u0000", a.readText())
        // Nobody else has changed it, so this goes on like it would on this computer.
        assertEquals("0123\u0000\u0000", reader.read(0, 100))
        val writer = open("/a", isWritable = true)
        writer.write("x", 6)
        files.resize("/a", 0)
        writer.write("y", 0)
        files.resize("/a", 2)
        assertEquals("y\u0000", a.readText())
        files.close(reader)
        files.close(writer)
    }

    /** kdav always has one, but the size must not be changed if something else can have changed in between. */
    @Test
    fun `a file without a version cannot have another size`() {
        FakeServer.always(FakeServer.found("/a")).use {
            assertFails(Failure.InvalidArgument) { RemoteFiles(WebDavClient(it.url)).resize("/a", 5) }
        }
    }

    @Test
    fun `a new time does not disturb whoever reads`() {
        a.writeText("0123456789")
        val file = open("/a")
        assertEquals("01234", file.read(0, 5))
        files.setModified("/a", Instant.ofEpochSecond(1_000_000_000))
        assertEquals("56789", file.read(5, 5))
        assertEquals(Instant.ofEpochSecond(1_000_000_000), look("/a").modified)
        files.setExecutable("/a", true)
        assertTrue(look("/a").isExecutable)
        files.close(file)
    }

    @Test
    fun `an open file can be moved`() {
        directory.resolve("d").createDirectory().resolve("a").writeText("hello")
        val reader = open("/d/a")
        val writer = open("/d/a", isWritable = true)
        writer.write("H", 0)
        files.move("/d", "/e")
        writer.write("!", 5)
        assertEquals("Hello!", reader.read(0, 100))
        files.close(reader)
        files.close(writer)
        assertEquals("Hello!", directory.resolve("e/a").readText())
        assertFalse(directory.resolve("d").exists())
    }

    /** The server may have done that when the question arrives, but the answer to us is still on its way. */
    @Test
    fun `a program can read a file while it is moved`() {
        val content = "hello".repeat(100_000)
        a.writeText(content)
        val reader = open("/a")
        assertEquals(content.take(10), reader.read(0, 10))
        val writer = files.open("/a", isWritable = true)
        for ((file, from, to) in listOf(Triple(reader, "/a", "/b"), Triple(writer, "/b", "/c"))) {
            var mover: Thread? = null
            server.beforeNext("GET $from") {
                mover = thread { files.move(from, to) }
                while (server.requests.none { it == "MOVE $from" }) Thread.sleep(1)
                while (directory.resolve(from.drop(1)).exists()) Thread.sleep(1)
            }
            assertEquals(content.substring(400_000, 400_010), file.read(400_000, 10))
            mover?.join()
        }
        directory.resolve("c").deleteExisting()
        assertFails(Failure.NotFound) { writer.read(0, 10) }
        for (file in listOf(reader, writer)) files.close(file)
    }

    @Test
    fun `a move replaces what it may`() {
        a.writeText("a")
        directory.resolve("b").writeText("b")
        assertFails(Failure.Exists) { files.move("/a", "/b", keepsOther = true) }
        files.move("/a", "/b")
        assertEquals("a", directory.resolve("b").readText())
        files.move("/b", "/c", keepsOther = true)
        files.createLink("/link", "b")
        files.move("/c", "/link")
        assertEquals("a", directory.resolve("link").readText())
        directory.resolve("d").createDirectory()
        assertFails(Failure.IsFolder) { files.move("/link", "/d") }
        assertFails(Failure.NotFolder) { files.move("/d", "/link") }
        directory.resolve("e").createDirectory().resolve("f").writeText("f")
        assertFails(Failure.NotEmpty) { files.move("/d", "/e") }
        files.move("/e", "/d")
        assertEquals("f", directory.resolve("d/f").readText())
        assertFails(Failure.NotFound) { files.move("/x", "/y") }
    }

    private val dateOfB get() = directory.resolve("b").getLastModifiedTime().toInstant()

    private fun write(path: String, date: Instant) {
        val file = directory.resolve(path)
        file.writeText(path)
        file.setLastModifiedTime(FileTime.from(date))
    }

    /** The server would give it a newer one than that of the file that it replaces (RFC 4918 section 8.8). */
    @Test
    fun `a file keeps its date when it is moved`() {
        val time = Instant.ofEpochSecond(2_000_000, 500)
        val old = time.minusSeconds(1_000)
        // The server also gives it a new one if both have the same.
        for ((date, requests) in listOf(old to 3, time.minusNanos(1) to 3, time to 3, time.plusNanos(1) to 1)) {
            write("a", date)
            write("b", time)
            look("/b")
            files.attributes("/a")
            assertEquals(requests, server.requestsOf { files.move("/a", "/b") }.size, "$date")
            assertEquals(date, dateOfB)
            assertEquals(date, files.attributes("/b").modified)
        }
        // The first attempt finds another file there, and the second one nothing.
        write("a", old)
        look("/b")
        files.attributes("/a")
        server.beforeNext("MOVE") { directory.resolve("b").deleteExisting() }
        assertEquals(listOf("MOVE /a", "PROPFIND /b", "MOVE /a"), server.requestsOf { files.move("/a", "/b") })
        assertEquals(old, dateOfB)
        // Somebody has changed it, and we only know that.
        write("a", old)
        write("b", time)
        look("/b")
        files.setExecutable("/a", true)
        files.move("/a", "/b")
        assertEquals(old, dateOfB)
    }

    /** A program would think that the file is still where it was. */
    @Test
    fun `a file has been moved even if it cannot get its date`() {
        val time = Instant.ofEpochSecond(2_000_000)
        write("a", time.minusSeconds(1))
        write("b", time)
        look("/b")
        files.attributes("/a")
        server.intercept = { if (it.startsWith("PROPPATCH")) 403 else null }
        files.move("/a", "/b")
        assertEquals("a", directory.resolve("b").readText())
    }

    /** The kernel looks for it again only once, so the program would get an error. */
    @Test
    fun `a file that others go on to change can be opened`() {
        a.writeText("one")
        look("/a")
        now += Duration.ofMillis(100).toNanos()
        a.writeText("the second")
        assertFails(Failure.Stale) { files.open("/a", isWritable = false) }
        files.attributes("/a")
        now += Duration.ofMillis(100).toNanos()
        a.writeText("the third one")
        val file = files.open("/a", isWritable = false)
        assertTrue(file.isDirect, "The kernel has another size")
        a.writeText("and a fourth one")
        assertEquals("and a fourth one", file.read(0, 100), "It has not read anything of the other one")
        a.writeText("the last")
        assertEquals("the last", file.read(0, 100), "It starts again")
        a.writeText("something else")
        assertFails(Failure.Stale) { file.read(4, 100) }
        files.close(file)
        a.writeText("and a fourth one")
        // This is how the kernel hears of our own changes.
        val writer = files.open("/a", isWritable = true, isAppending = true)
        for (text in listOf("!", "?")) {
            writer.file.write(ByteBuffer.wrap(text.toByteArray()), Place.End)
            writer.file.flush()
            files.close(files.open("/a", isWritable = true, isAppending = true))
            files.close(files.open("/a", isWritable = false))
        }
        files.close(writer)
        assertEquals("and a fourth one!?", a.readText())
    }

    @Test
    fun `a move does not replace what somebody else has just put there`() {
        val target = directory.resolve("b")
        a.writeText("a")
        server.beforeNext("MOVE") { target.createDirectory().resolve("precious").writeText("b") }
        assertFails(Failure.IsFolder) { files.move("/a", "/b") }
        target.toFile().deleteRecursively()
        target.writeText("old")
        server.beforeNext("MOVE") { target.writeText("newer") }
        files.move("/a", "/b") // now it knows what it replaces
        assertEquals("a", target.readText())
        a.writeText("a")
        server.intercept = { if (it.startsWith("MOVE")) 412 else null }
        assertFails(Failure.Busy) { files.move("/a", "/b") }
        server.intercept = { if (it == "PROPFIND /b") 500 else null }
        now += Duration.ofSeconds(2).toNanos() // so that it has to ask
        assertFails(Failure.InputOutput) { files.move("/a", "/b") }
    }

    @Test
    fun `only an empty folder is deleted`() {
        files.createFolder("/d")
        assertFails(Failure.Exists) { files.createFolder("/d") }
        assertFails(Failure.NotFound) { files.createFolder("/x/y") }
        val file = directory.resolve("d/file").apply { writeText("precious") }
        assertFails(Failure.NotEmpty) { files.deleteFolder("/d") }
        // As with `rm -r`, all of this is in one second.
        file.deleteExisting()
        server.beforeNext("DELETE") {
            Thread.sleep(20) // longer than a tick of the clock that ZFS uses
            file.writeText("precious")
        }
        assertFails(Failure.NotEmpty) { files.deleteFolder("/d") }
        assertEquals("precious", file.readText())
        files.delete("/d/file")
        files.deleteFolder("/d")
        a.writeText("a")
        assertFails(Failure.NotFound) { files.deleteFolder("/a") }
        assertFailsWith<StatusException> { files.deleteFolder("/d") }
        assertEquals("a", a.readText())
        FakeServer.always(FakeServer.multiStatus()).use {
            assertFails(Failure.NotFolder) { RemoteFiles(WebDavClient(it.url)).deleteFolder("/d") }
            assertEquals(listOf("PROPFIND"), it.requests.map { request -> request.method })
        }
    }

    // What takes only as many requests as it has to, because each is a round trip

    /** The kernel gets the attributes of all files in the folder at [path], like for `ls -l`. */
    private fun list(path: String = "/") {
        now += Duration.ofSeconds(2).toNanos()
        val listing = files.list(path)
        for (entry in listing.allEntries()) if (files.isCurrent(path, listing, entry)) {
            files.toldInList(path, listing, entry)
        }
    }

    @Test
    fun `a file from a list is opened and read with one request`() {
        a.writeText("hello")
        list()
        val requests = server.requestsOf {
            val file = files.open("/a", isWritable = false)
            assertEquals("hello", file.read(0, 4096))
            files.close(file)
        }
        assertEquals(listOf("GET /a"), requests)
        a.writeText("another")
        now += Duration.ofSeconds(2).toNanos()
        assertFails(Failure.Stale) { files.open("/a", isWritable = false) }
        assertEquals("another", open("/a").read(0, 4096))
        list()
        a.deleteExisting()
        a.createDirectory()
        now += Duration.ofSeconds(2).toNanos()
        assertFails(Failure.Stale) { files.open("/a", isWritable = false) }
    }

    @Test
    fun `a link in a list leads to where it should`() {
        assertTrue(client.createLink("/link", "a"))
        now += Duration.ofSeconds(2).toNanos()
        files.list("/")
        assertEquals("a", files.attributes("/link").target)
    }

    @Test
    fun `an empty file or one to write is only looked for`() {
        fun open() = server.requestsOf {
            files.close(files.open("/a", isWritable = false))
            files.close(files.open("/b", isWritable = true))
        }
        for (name in listOf("a", "b")) directory.resolve(name).createFile()
        list()
        assertEquals(emptyList(), open())
        now += Duration.ofSeconds(2).toNanos()
        // Somebody may just be writing the empty one. For the other one, a list is enough.
        assertEquals(listOf("PROPFIND /a", "PROPFIND /"), open())
    }

    @Test
    fun `all files of a folder are read with one request for each`() {
        val names = (10..29).map { "$it" }
        for (name in names) directory.resolve(name).writeText("this is $name")
        list()
        val requests = server.requestsOf {
            for (name in names) {
                val file = files.open("/$name", isWritable = false)
                assertEquals("this is $name", file.read(0, 4096))
                files.close(file)
            }
        }
        assertEquals(names.map { "GET /$it" }, requests.sorted())
        // The kernel has the content now, so only the versions are needed, and they are in the list.
        list()
        val again = server.requestsOf {
            for (name in names) {
                val file = files.open("/$name", isWritable = false)
                assertTrue(file.keepsCache)
                files.close(file)
            }
        }
        assertEquals(emptyList(), again)
        directory.resolve(names[5]).writeText("something else")
        list()
        val file = files.open("/${names[5]}", isWritable = false)
        assertFalse(file.keepsCache)
        assertEquals("something else", file.read(0, 4096))
        files.close(file)
    }

    @Test
    fun `the kernel can ask again for all files that it got with a list`() {
        repeat(1500) { directory.resolve("$it").createFile() }
        list()
        fun ask() = server.requestsOf { repeat(1500) { assertTrue(files.attributes("/$it").isFile) } }
        assertEquals(emptyList(), ask())
        now += Duration.ofSeconds(2).toNanos()
        val requests = ask()
        assertEquals(1, requests.count { it == "PROPFIND /" })
        // Answers take no time on this clock, so it may ask for some files alone before the list has them.
        assertTrue(requests.size < 20, "$requests")
    }

    /** The kernel looks for it once more, and then the program gets an error if that is still wrong. */
    @Test
    fun `a file that somebody else has changed is not in the old list anymore`() {
        a.writeText("hello")
        list()
        assertEquals(5, files.attributes("/a").size)
        a.writeText("another")
        now += Duration.ofMillis(100).toNanos()
        assertFails(Failure.Stale) { files.open("/a", isWritable = false) }
        now += Duration.ofMillis(100).toNanos()
        assertEquals(7, files.attributes("/a").size)
        files.close(files.open("/a", isWritable = false))
    }

    /** With what is only in the list, the kernel would first read the version that is not there anymore. */
    @Test
    fun `a file is read again if the kernel does not have the version in the list`() {
        a.writeText("hello")
        files.close(open("/a"))
        a.writeText("another")
        list()
        a.writeText("one more")
        now += Duration.ofMillis(100).toNanos()
        assertFails(Failure.Stale) { files.open("/a", isWritable = false) }
        assertEquals(8, files.attributes("/a").size)
        val file = files.open("/a", isWritable = false)
        assertEquals("one more", file.read(0, 100))
        files.close(file)
    }

    @Test
    fun `new files in a new folder are not looked for`() {
        val requests = server.requestsOf {
            files.createFolder("/d")
            for (name in listOf("a", "b")) {
                assertFails(Failure.NotFound) { files.attributes("/d/$name") }
                files.close(create("/d/$name", isExclusive = true))
            }
        }
        assertEquals(listOf("MKCOL /d/", "PUT /d/a", "PUT /d/b"), requests)
    }

    @Test
    fun `what we have changed is in the next list`() {
        fun names() = files.list("/").allEntries().map { it.name }.toSet() - setOf(".", "..")
        a.writeText("a")
        assertEquals(setOf("a"), names())
        files.close(create("/b"))
        assertEquals(setOf("a", "b"), names())
        files.delete("/a")
        assertEquals(setOf("b"), names())
        files.createFolder("/d")
        files.move("/b", "/d/c")
        assertEquals(setOf("d"), names())
        assertEquals(setOf(".", "..", "c"), files.list("/d").allEntries().map { it.name }.toSet())
    }

    @Test
    fun `files that nobody reads do not fill the memory`() {
        val names = (1..17).map { "$it" }
        for (name in names) directory.resolve(name).writeText(name)
        list()
        val opened = names.reversed().map { files.open("/$it", isWritable = false) }
        val requests = server.requestsOf { opened.forEach { assertTrue(it.read(0, 100).isNotEmpty()) } }
        assertEquals(1, requests.count { it.startsWith("GET /17") }, "$requests")
        opened.forEach(files::close)
    }

    @Test
    fun `a file that we have changed is known without asking`() {
        val file = create("/a")
        val changes = listOf<() -> Unit>(
            { file.write("hello world", 0) }, { file.write("HE", 0) }, { file.write("!!", 10) },
            { files.resize("/a", 20) }, { files.resize("/a", 5) }, { files.setExecutable("/a", true) },
            { files.setModified("/a", Instant.ofEpochSecond(1_000_000_000)) }, { files.resize("/a", 0) },
        )
        for ((index, change) in changes.withIndex()) {
            var known: Attributes? = null
            val requests = server.requestsOf {
                change()
                known = files.attributes("/a")
            }
            // To give it another size, it has to know which one it has.
            val isResized = index in 3..4
            assertEquals(isResized, requests.any { it.startsWith("PROPFIND") }, "$index: $requests")
            assertEquals(look("/a"), known, "$index")
        }
        files.close(file)
    }

    @Test
    fun `a new time for a file that is not open takes one request`() {
        val time = Instant.ofEpochSecond(1_000_000_000)
        a.writeText("hello")
        look("/a")
        assertEquals(listOf("PROPPATCH /a"), server.requestsOf { files.setModified("/a", time) })
        assertEquals(5, files.attributes("/a").size)
        look("/a")
        assertEquals(listOf("PROPPATCH /a"), server.requestsOf { files.setExecutable("/a", true) })
        assertTrue(files.attributes("/a").isExecutable)
    }

    /** This is what cp does before it closes the file. */
    @Test
    fun `the last part of a file is sent together with its new time`() {
        val time = Instant.ofEpochSecond(1_000_000_000, 123_456_789)
        val file = create("/a")
        val requests = server.requestsOf {
            file.write("hello", 0)
            files.setModified("/a", time)
            file.file.flush()
            assertEquals(time, files.attributes("/a").modified)
        }
        assertEquals(listOf("PATCH /a"), requests)
        assertEquals("hello", a.readText())
        assertEquals(time, a.getLastModifiedTime().toInstant())
        assertEquals(look("/a"), files.attributes("/a"))
        // Then there is nothing left to send with it.
        assertEquals(listOf("PROPPATCH /a"), server.requestsOf { files.setModified("/a", time.plusNanos(1)) })
        // Somebody else has changed the file, so it takes more, but the file has to get the time.
        a.writeText("another")
        file.append("!")
        files.setModified("/a", time)
        assertEquals("another!", a.readText())
        assertEquals(time, a.getLastModifiedTime().toInstant())
        files.close(file)
    }

    @Test
    fun `the time is set separately if the server does not do both at once`() {
        val old = RemoteFiles(WebDavClient(server.url)) // it has not asked what the server can do
        val file = old.create("/a", isExecutable = false, isExclusive = true, isWritable = true)
        val requests = server.requestsOf {
            file.write("hello", 0)
            old.setModified("/a", Instant.ofEpochSecond(1_000_000_000, 5))
        }
        assertEquals(listOf("PATCH /a", "PROPPATCH /a"), requests)
        assertEquals(Instant.ofEpochSecond(1_000_000_000), a.getLastModifiedTime().toInstant())
        old.close(file)
        old.close()
    }

    @Test
    fun `an error with the last part or its time is not lost`() {
        val file = create("/a")
        file.write("hello", 0)
        // The server cannot have such a time, and does not say so with PATCH.
        val requests = server.requestsOf {
            assertFailsWith<IOException> { files.setModified("/a", Instant.parse("1960-01-01T00:00:00Z")) }
        }
        assertEquals(listOf("PATCH /a", "PROPPATCH /a"), requests)
        assertEquals("hello", a.readText())
        server.intercept = { if (it.startsWith("PATCH")) 507 else null }
        file.write("x", 0)
        files.setModified("/a", Instant.EPOCH)
        assertFails(Failure.NoSpace) { file.file.flush() }
        server.intercept = { null }
        assertEquals("hello", a.readText())
        assertEquals(Instant.EPOCH, a.getLastModifiedTime().toInstant())
        files.close(file)
    }

    /** Otherwise the kernel would get the size of a file that is not there anymore. */
    @Test
    fun `what somebody else has changed is asked for`() {
        a.writeText("hello")
        look("/a")
        a.writeText("another")
        val requests = server.requestsOf { files.setModified("/a", Instant.ofEpochSecond(1_000_000_000)) }
        assertEquals(listOf("PROPPATCH /a", "PROPPATCH /a", "PROPFIND /a"), requests)
        assertEquals(look("/a"), files.attributes("/a"))
        assertEquals(7, files.attributes("/a").size)
        a.writeText("one more")
        files.setExecutable("/a", true)
        assertEquals(8, files.attributes("/a").size)
        server.intercept = { if (it == "PROPPATCH /a") 500 else null }
        assertFails(Failure.InputOutput) { files.setModified("/a", Instant.EPOCH) }
    }

    /** Before this, kdav did not say which version it had made. */
    @Test
    fun `an old server is asked for the new version`() = FakeServer.agreeing().use {
        val old = RemoteFiles(WebDavClient(it.url))
        old.setModified("/a", Instant.EPOCH)
        assertEquals(listOf("PROPPATCH /a", "PROPFIND /a"), it.requests.map(Any::toString))
        old.attributes("/a")
        old.setExecutable("/a", true)
        assertEquals("PROPPATCH /a", it.requests.last().toString())
    }

    @Test
    fun `an emptied file is known without asking`() {
        a.writeText("hello")
        files.setExecutable("/a", true)
        look("/a")
        val requests = server.requestsOf {
            files.close(files.open("/a", isWritable = true, clears = true))
            assertEquals(0, files.attributes("/a").size)
            assertTrue(files.attributes("/a").isExecutable)
        }
        assertEquals(listOf("PUT /a"), requests)
        assertEquals(files.attributes("/a").etag, look("/a").etag)
        now += Duration.ofSeconds(2).toNanos()
        files.resize("/a", 0) // now it is not known anymore whether it can be executed
        assertTrue(files.attributes("/a").isExecutable)
    }

    @Test
    fun `a new folder is known without asking`() {
        val requests = server.requestsOf {
            files.createFolder("/d")
            assertTrue(files.attributes("/d").isFolder)
        }
        assertEquals(listOf("MKCOL /d/"), requests)
        assertEquals(look("/d").copy(modified = Instant.EPOCH), Attributes(isFolder = true))
        assertEquals(listOf("PROPFIND /d/", "DELETE /d/"), server.requestsOf { files.deleteFolder("/d") })
    }

    @Test
    fun `a file is moved without asking for what the kernel knows`() {
        assertFails(Failure.NotFound) { look("/b") }
        a.writeText("one")
        look("/a")
        assertEquals(listOf("MOVE /a"), server.requestsOf { files.move("/a", "/b") })
        // This is how most programs save a file.
        files.close(create("/new").apply { write("two", 0) })
        files.attributes("/b")
        assertEquals(listOf("MOVE /new"), server.requestsOf { files.move("/new", "/b") })
        assertEquals("two", directory.resolve("b").readText())
        directory.resolve("d").createDirectory()
        look("/d")
        assertEquals(listOf("MOVE /d/"), server.requestsOf { files.move("/d", "/e") })
    }

    /** What the kernel knows can be a second old. */
    @Test
    fun `a move replaces only what is really there`() {
        val b = directory.resolve("b")
        look("/b".also { b.writeText("old") })
        write("b", Instant.ofEpochSecond(2_000_000))
        a.writeText("a")
        assertEquals(
            listOf("PROPFIND /a", "MOVE /a", "PROPFIND /b", "MOVE /a"),
            server.requestsOf { files.move("/a", "/b") }.also { assertEquals("a", b.readText()) },
        )
        a.writeText("a")
        look("/b")
        b.deleteExisting()
        files.move("/a", "/b")
        assertEquals("a", b.readText())
        a.writeText("a")
        look("/b")
        b.deleteExisting()
        b.createDirectory().resolve("precious").writeText("b")
        assertFails(Failure.IsFolder) { files.move("/a", "/b") }
        assertFails(Failure.NotFound) { look("/c") }
        directory.resolve("c").writeText("c")
        assertFails(Failure.Exists) { files.move("/a", "/c", keepsOther = true) }
        assertEquals("c", directory.resolve("c").readText())
    }

    @Test
    fun `links lead only to where the server can say`() {
        assertFails(Failure.NotPermitted) { files.createLink("/link", "/etc") }
        files.createLink("/link", "../x")
        assertEquals("../x", look("/link").target)
        // The kernel looks before it asks for a new one, but somebody else can have made it since.
        assertFails(Failure.Exists) { files.createLink("/link", "../y") }
        assertEquals("../x", look("/link").target)
        files.delete("/link")
        assertFails(Failure.NotFound) { look("/link") }
        assertFails(Failure.NotFound) { files.createLink("/missing/link", "x") }
    }

    @Test
    fun `there is always an answer about the room`() {
        assertTrue(files.quota().used > 0)
        FakeServer.always(FakeServer.multiStatus()).use {
            assertTrue(RemoteFiles(WebDavClient(it.url)).quota().available > 0)
        }
    }
}
