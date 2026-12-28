package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.TestServer
import io.bouckaert.kdav.fuse.client.Place
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What happens if a file is changed just when a program opens it. [RemoteFilesTest] has everything else. */
class OpenFileTest {
    private val server = TestServer()
    private val client = server.client()
    private val kernel = KernelView()
    private val blocks = Blocks(2)
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private val file = OpenFile("/a", client, kernel, blocks, timer)

    init {
        server.directory.resolve("a").writeText("hello")
    }

    private val before = client.find("/a")
    private val change = kernel.change
    private val handle = Handle(file, before.etag, keepsCache = false, isDirect = false, client, kernel, blocks)

    @AfterTest
    fun cleanUp() {
        handle.close()
        timer.shutdownNow()
        client.close()
        server.close()
    }

    private fun addWorld() {
        file.write(ByteBuffer.wrap(" world".toByteArray()), Place.End)
        file.flush()
    }

    private fun read(): String {
        val memory = ByteBuffer.allocate(100)
        val count = handle.read(memory, 0)
        return String(memory.array(), 0, count)
    }

    @Test
    fun `a change after a program has opened the file is one that it knows`() {
        file.add(handle, before, change)
        assertEquals(before.etag, file.etag)
        addWorld()
        assertEquals(file.etag, handle.version)
        assertFalse(handle.isDirect)
        assertEquals("hello world", read())
    }

    /** The kernel may not use the old size then, and the next change has to be about the new version. */
    @Test
    fun `a change before that is found by reading`() {
        addWorld()
        val current = file.etag
        file.add(handle, before, change)
        assertEquals(current, file.etag)
        assertTrue(handle.isDirect)
        assertEquals("hello world", read())
        assertEquals(current, handle.version)
    }

    /** What is sent late is sent by the [timer], and nobody hears of an error there. */
    @Test
    fun `a program is told that something is lost because there was no memory to send it`() {
        val isFull = AtomicBoolean()
        val blocks = Blocks { if (isFull.get()) throw OutOfMemoryError() else ByteBuffer.allocateDirect(it) }
        val file = OpenFile("/a", client, kernel, blocks, timer)
        file.write(ByteBuffer.wrap(" world".toByteArray()), Place.End)
        isFull.set(true)
        timer.schedule({ }, 1, TimeUnit.SECONDS).get() // this comes after what the timer has to do for the file
        isFull.set(false)
        assertFailsWith<OutOfMemoryError> { file.flush() }
        file.flush() // it is told only once
        assertEquals("hello", server.directory.resolve("a").readText())
    }
}
