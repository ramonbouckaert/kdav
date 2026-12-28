package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.TestServer
import io.bouckaert.kdav.fuse.client.WebDavClient
import java.nio.ByteBuffer
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.io.path.writeBytes
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

private const val MIB = 1 shl 20

/** What the server is asked for when the kernel reads a file. */
class ReadAheadTest {
    /** The first and the last byte of each part. */
    private val ranges = CopyOnWriteArrayList<Pair<Int, Int>>()
    private val server = TestServer(onCall = { call ->
        call.request.headers["Range"]?.substringAfter('=')?.split('-')?.let { (first, last) ->
            ranges += first.toInt() to last.toInt()
        }
    })
    private val client = server.client()
    private val blocks = Blocks(6)
    private var now = 0L
    private val content = Random(1).nextBytes(8 * MIB + 1000)

    init {
        server.directory.resolve("a").writeBytes(content)
    }

    private val etag = client.find("/a").etag!!
    private val ahead = ahead()

    private fun ahead(start: Start? = null) = ReadAhead(client, blocks, start) { now }

    @AfterTest
    fun cleanUp() {
        ahead.clear()
        assertNotNull(List(6) { blocks.take() }.last(), "All blocks must have been given back")
        client.close()
        server.close()
    }

    private fun read(offset: Int, size: Int, ahead: ReadAhead = this.ahead) {
        val memory = ByteBuffer.allocate(size)
        val count = ahead.read("/a", etag, offset.toLong(), memory)
        val expected = content.copyOfRange(minOf(offset, content.size), minOf(offset + size, content.size))
        assertContentEquals(expected, memory.array().copyOf(count), "$offset")
    }

    /** Nobody waits for the last request, so it can arrive later. */
    private fun awaitRanges(count: Int) {
        val end = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        while (ranges.size < count && System.nanoTime() < end) Thread.sleep(5)
    }

    /** The kernel does this for a program that reads much at once, and either of the two can arrive first. */
    @Test
    fun `nothing is asked for twice when two large reads come at the same time`() {
        val failures = CopyOnWriteArrayList<Throwable>()
        for (first in 0..8 step 2) {
            val order = if (first % 4 == 0) listOf(first, first + 1) else listOf(first + 1, first)
            order.map { index ->
                thread { runCatching { read(index * MIB, MIB) }.onFailure(failures::add) }.also { Thread.sleep(5) }
            }.forEach { it.join() }
        }
        assertEquals(emptyList(), failures)
        assertEquals(ranges.map { it.first }.distinct().sorted(), ranges.map { it.first }.sorted())
        assertEquals((0..8).map { it * MIB }, ranges.map { it.first }.filter { it < content.size }.sorted())
    }

    @Test
    fun `a read can need two blocks`() {
        read(0, 200_000)
        read(200_000, 200_000)
        for (offset in 400_000..<content.size step MIB) read(offset, MIB)
        val starts = ranges.map { it.first }
        assertEquals(listOf(0) + (200_000..<content.size step MIB), starts.sorted())
    }

    /** Somebody else can add to the file, and then the program should get that after a second. */
    @Test
    fun `the end of the file is asked for again only later`() {
        for (offset in 0..<content.size step MIB) read(offset, MIB)
        val count = ranges.size
        read(8 * MIB, MIB)
        assertEquals(count, ranges.size)
        now += Duration.ofSeconds(1).toNanos()
        read(8 * MIB, MIB)
        assertEquals(content.size, ranges.last().first)
        read(content.size + 5, 10)
        assertEquals(count + 2, ranges.size)
    }

    @Test
    fun `a program that reads somewhere else gets only that`() {
        for (offset in 0..<MIB step 128 * 1024) read(offset, 128 * 1024)
        awaitRanges(3) // with the block that comes after these
        ranges.clear()
        read(5 * MIB, 4096)
        read(3 * MIB, 4096)
        read(7 * MIB, 4096)
        assertEquals(listOf(5, 3, 7).map { it * MIB to it * MIB + 4095 }, ranges.toList())
        for (offset in 4 * MIB..<5 * MIB step 128 * 1024) read(offset, 128 * 1024)
        val expected = setOf(4 * MIB, 4 * MIB + 128 * 1024, 5 * MIB + 128 * 1024)
        awaitRanges(6)
        assertEquals(expected, ranges.drop(3).map { it.first }.toSet())
    }

    @Test
    fun `without blocks it reads what is needed`() {
        val taken = List(6) { blocks.take()!! }
        read(0, MIB)
        read(MIB, MIB)
        assertEquals(listOf(0 to MIB - 1, MIB to 2 * MIB - 1), ranges.toList())
        taken.drop(5).forEach(blocks::giveBack)
        read(2 * MIB, MIB)
        read(3 * MIB, MIB)
        taken.take(5).forEach(blocks::giveBack)
        assertEquals(4, ranges.size)
    }

    @Test
    fun `what came when the file was opened is used once, and only within a second`() {
        fun start() = Start(client, "/a", content.size.toLong()) { now }.also { it.await() }
        val size = Start.SIZE.toInt()
        val fresh = ahead(start())
        ranges.clear()
        read(0, 1000, fresh)
        read(1000, size - 1000, fresh)
        assertEquals(emptyList(), ranges.toList())
        read(size, 5, fresh)
        read(0, 5, fresh)
        assertEquals(listOf(size to size + 4, 0 to 4), ranges.toList())

        val old = ahead(start())
        now += Duration.ofSeconds(1).toNanos()
        ranges.clear()
        read(0, 5, old)
        val other = ahead(start().also { it.forget() })
        read(0, 5, other)
        assertEquals(2, ranges.count { it == 0 to 4 })
        val changed = ahead(start()).also { it.clear() }
        read(0, 5, changed)
        assertEquals(3, ranges.count { it == 0 to 4 })
    }

    /** Like a player that somebody has paused. The blocks are for all files, so others may need them more. */
    @Test
    fun `what a program does not go on to read is given back`() {
        repeat(3) { read(it * MIB / 4, MIB / 4) }
        awaitRanges(3)
        val before = ranges.toList()
        fun free() = generateSequence { blocks.take() }.toList().onEach(blocks::giveBack).size
        now += Duration.ofMinutes(2).toNanos() - 1
        ahead.forgetOld()
        read(3 * MIB / 4, 5)
        assertEquals(before, ranges.toList(), "it is still there")
        now += Duration.ofMinutes(2).toNanos()
        assertEquals(true, free() < 6)
        ahead.forgetOld()
        assertEquals(6, free())
        read(3 * MIB / 4 + 5, 5)
        assertEquals(before.size + 1, ranges.size)
    }

    /** RFC 9110 section 14.4 allows that. */
    @Test
    fun `a server need not say how long the file is`() {
        FakeServer.answering { request ->
            val (first, last) = request["Range"]!!.substringAfter('=').split('-').map { it.toInt() }
            val end = minOf(last, 3 * MIB / 2 - 1)
            if (first > end) FakeServer.empty(416)
            else "HTTP/1.1 206 Partial Content\nContent-Range: bytes $first-$end/*\nETag: \"e\"\n" +
                "Content-Length: ${end - first + 1}\n\n" + "a".repeat(end - first + 1)
        }.use {
            val ahead = ReadAhead(WebDavClient(it.url), Blocks())
            val counts = listOf(0L, MIB.toLong()).map { offset ->
                ahead.read("/a", "\"e\"", offset, ByteBuffer.allocate(MIB))
            }
            assertEquals(listOf(MIB, MIB / 2), counts)
            ahead.clear()
        }
    }
}
