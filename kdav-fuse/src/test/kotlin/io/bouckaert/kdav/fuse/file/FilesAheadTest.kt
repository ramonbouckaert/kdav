package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.TestServer
import java.time.Duration
import kotlin.io.path.createDirectory
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class FilesAheadTest {
    private var now = 0L
    private val server = TestServer()
    private val client = server.client()
    private val kernel = KernelView { now }
    private val folders = Folders(client, kernel) { now }
    private val files = FilesAhead(client, kernel, folders) { now }

    @AfterTest
    fun cleanUp() {
        client.close()
        server.close()
    }

    private fun pass(milliseconds: Long) {
        now += Duration.ofMillis(milliseconds).toNanos()
    }

    /** Makes a folder with many files, and returns their paths in the order in which the server lists them. */
    private fun createFiles(folder: String = "d"): List<String> {
        val directory = server.directory.resolve(folder).createDirectory()
        repeat(30) { directory.resolve("$it").writeText("this is $it") }
        return folders.list("/$folder").use { list ->
            list.allEntries().map { it.name }.filter { it !in listOf(".", "..") }.map { "/$folder/$it" }
        }
    }

    /** The files that the server is asked for because of [action], as soon as there are [count]. */
    private fun asked(count: Int, action: () -> Unit): Set<String> =
        server.requestsOf(count, action).map { it.removePrefix("GET ") }.toSet()

    private fun Start?.read(): String? = this?.await()?.content?.let { Charsets.UTF_8.decode(it).toString() }

    /** Opens the first two of these [paths], and waits until the answers are there that this has asked for. */
    private fun openTwo(paths: List<String>) {
        paths.take(2).forEach(files::open)
        Thread.sleep(300)
    }

    @Test
    fun `a program that opens one file after the other finds the next ones there`() {
        val paths = createFiles()
        assertEquals(emptySet(), asked(0) { assertNull(files.open(paths[0])) }, "one file can be all that it needs")
        pass(100)
        assertEquals(paths.subList(2, 10).toSet(), asked(8) { assertNull(files.open(paths[1])) })
        pass(100)
        val next = asked(1) { assertEquals("this is ${paths[2].drop(3)}", files.open(paths[2]).read()) }
        assertEquals(setOf(paths[10]), next)
        assertEquals(emptySet(), asked(0) { assertNull(files.open(paths[2]), "each answer is used once") })
        assertNull(files.open("/elsewhere/a"))
    }

    @Test
    fun `an answer is used only within a second`() {
        val paths = createFiles()
        openTwo(paths)
        pass(999)
        files.forgetOld()
        assertNotNull(files.open(paths[2]))
        pass(1)
        files.forgetOld()
        assertNull(files.open(paths[3]))
    }

    @Test
    fun `an answer from before a change of ours is not used`() {
        val paths = createFiles()
        openTwo(paths)
        kernel.changed(paths[2])
        assertNull(files.open(paths[2]))
        assertNotNull(files.open(paths[3]))
    }

    @Test
    fun `only small files are asked for, and only if the kernel does not have them`() {
        val paths = createFiles()
        fun change(path: String, size: Long) {
            server.directory.resolve(path.drop(1)).writeBytes(ByteArray(size.toInt()))
        }
        change(paths[2], 0)
        change(paths[3], Start.SIZE + 1)
        change(paths[4], Start.SIZE)
        pass(2000)
        val listing = folders.list("/d")
        listing.allEntries()
        kernel.setCached(paths[5], listing.lastOf(paths[5].drop(3))?.etag)
        kernel.setCached(paths[6], "\"an older version\"")
        files.open(paths[0])
        assertEquals(listOf(4, 6, 7, 8, 9).map(paths::get).toSet(), asked(5) { files.open(paths[1]) })
    }

    /** They take memory until somebody opens them. */
    @Test
    fun `only so many files are asked for at the same time`() {
        val folders = listOf("a", "b", "c").associateWith(::createFiles)
        val asked = asked(16) { for (paths in folders.values) for (path in paths.take(2)) files.open(path) }
        assertEquals(listOf("a", "b").flatMap { folders.getValue(it).subList(2, 10) }.toSet(), asked)
    }
}
