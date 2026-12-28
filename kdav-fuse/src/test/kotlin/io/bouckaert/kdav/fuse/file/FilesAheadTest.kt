package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.TestServer
import io.bouckaert.kdav.fuse.client.Attributes
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectory
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class FilesAheadTest {
    private val server = TestServer()
    private val client = server.client()
    private var now = 0L
    private val kernel = KernelView { now }
    private val files = FilesAhead(client, kernel) { now }
    private val names = (10..30).map { "$it" }

    init {
        val directory = server.directory.resolve("d").createDirectory()
        for (name in names) directory.resolve(name).writeText(name)
        files.listed("/d", listing(names.associateWith { 2L }))
    }

    @AfterTest
    fun cleanUp() {
        client.close()
        server.close()
    }

    private fun listing(sizes: Map<String, Long>) = Listing().apply {
        add("folder", Attributes(isFolder = true))
        for ((name, size) in sizes) add(name, Attributes(size = size))
    }

    private fun pass(duration: Duration) {
        now += duration.toNanos()
    }

    /** The names of the files that the server is asked for because of [action], as soon as there are [count]. */
    private fun asked(count: Int, action: () -> Unit): List<String> {
        server.requestsOf(action)
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (server.requests.size < count && System.nanoTime() < end) Thread.sleep(5)
        return server.requests.map { it.removePrefix("GET /d/") }.sorted()
    }

    private fun read(start: Start?): String? = start?.await()?.content?.let { Charsets.UTF_8.decode(it).toString() }

    @Test
    fun `the next files are asked for when two are opened in order`() {
        assertEquals(emptyList(), asked(0) { assertNull(files.open("/d/10")) })
        assertEquals(names.subList(2, 10), asked(8) { assertNull(files.open("/d/11")) })
        assertEquals(listOf("20"), asked(1) { assertEquals("12", read(files.open("/d/12"))) })
        assertEquals(emptyList(), asked(0) { assertNull(files.open("/d/12"), "it is used once") })
        assertNull(files.open("/other"))
    }

    @Test
    fun `an answer is used only within a second`() {
        files.open("/d/10")
        asked(8) { files.open("/d/11") }
        Thread.sleep(500) // until the answers are there
        pass(Duration.ofSeconds(1))
        assertEquals(names.subList(3, 11), asked(8) { assertNull(files.open("/d/12")) })
    }

    @Test
    fun `only what is too old is forgotten`() {
        files.open("/d/10")
        asked(8) { files.open("/d/11") }
        files.forgetOld()
        assertEquals("12", read(files.open("/d/12")))
        Thread.sleep(500) // until the answers are there
        pass(Duration.ofSeconds(1))
        files.forgetOld()
        assertEquals(names.subList(4, 12), asked(8) { assertNull(files.open("/d/13")) })
        Thread.sleep(500)
        pass(Duration.ofMinutes(1))
        files.forgetOld()
        assertEquals(emptyList(), asked(0) { assertNull(files.open("/d/14")) })
    }

    @Test
    fun `what we have changed since is not used`() {
        files.open("/d/10")
        files.open("/d/11")
        kernel.changed("/d/12")
        assertNull(files.open("/d/12"))
        assertNotNull(files.open("/d/13"))
    }

    @Test
    fun `only small files that the kernel does not have are asked for`() {
        kernel.setCached("/d/12", "\"a\"")
        val sizes = mapOf("10" to 2L, "11" to 2L, "12" to 2L, "13" to 0L, "14" to Start.SIZE + 1, "15" to Start.SIZE)
        files.listed("/d", listing(sizes))
        assertEquals(listOf("15"), asked(1) { listOf("10", "11").forEach { files.open("/d/$it") } })
    }

    @Test
    fun `a folder is remembered for a while, if it is not large`() {
        files.open("/d/10")
        pass(Duration.ofMinutes(1))
        assertEquals(emptyList(), asked(0) { files.open("/d/11") })
        files.listed("/d", listing(names.associateWith { 2L }))
        files.open("/d/10")
        files.listed("/d", listing((1..1000).associate { "$it" to 2L }))
        assertEquals(emptyList(), asked(0) { files.open("/d/11") })
        files.listed("/d", listing(names.associateWith { 2L }))
        files.open("/d/10")
        repeat(8) { files.listed("/$it", listing(emptyMap())) }
        assertEquals(emptyList(), asked(0) { files.open("/d/11") })
    }
}
