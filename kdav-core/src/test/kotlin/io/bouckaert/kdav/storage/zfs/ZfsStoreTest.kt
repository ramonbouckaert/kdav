package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.CONTENT_LANGUAGE
import io.bouckaert.kdav.contentLanguage
import io.bouckaert.kdav.createTestDirectory
import io.bouckaert.kdav.dav
import io.bouckaert.kdav.davElement
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.UserDefinedFileAttributeView
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class ZfsStoreTest {
    private val directory = createTestDirectory()
    private val store = ZfsStore(directory)
    private val file = ResourcePath(listOf("a"))

    @AfterTest
    fun cleanUp() {
        directory.toFile().deleteRecursively()
    }

    private suspend fun put(text: String, check: (Resource?) -> Unit = {}) =
        store.put(file, null, emptyMap(), check) { it.write(ByteBuffer.wrap(text.toByteArray())) }

    @Test
    fun `a root that is not on ZFS is refused`() {
        assertFailsWith<IllegalArgumentException> { ZfsStore(Path.of("/proc")) }
    }

    @Test
    fun `replacing content keeps hard links and foreign attributes`() = runBlocking<Unit> {
        put("one")
        val path = directory.resolve("a")
        Files.createLink(directory.resolve("b"), path)
        Files.setAttribute(path, "user:other", ByteBuffer.wrap("kept".toByteArray()))
        put("two")
        assertEquals("two", directory.resolve("b").readText())
        assertEquals("kept", String(Files.getAttribute(path, "user:other") as ByteArray))
    }

    @Test
    fun `a failed upload changes nothing and leaves nothing behind`() = runBlocking<Unit> {
        put("one")
        assertFailsWith<IllegalStateException> {
            store.put(file, null, emptyMap(), {}) {
                it.write(ByteBuffer.wrap("tw".toByteArray()))
                error("connection lost")
            }
        }
        assertEquals("one", directory.resolve("a").readText())
        assertEquals(listOf("a"), directory.listDirectoryEntries().map { it.name })
    }

    @Test
    fun `every overwrite gets a new entity tag`() = runBlocking<Unit> {
        val tags = (1..200).map { put("%03d".format(it)).resource.etag }
        assertEquals(tags.size, tags.toSet().size)
    }

    @Test
    fun `only one of several concurrent creations succeeds`() = runBlocking<Unit> {
        repeat(20) {
            val results = (1..8).map { n ->
                async(Dispatchers.IO) { runCatching { put("$n") { existing -> check(existing == null) } } }
            }.awaitAll()
            assertEquals(1, results.count { it.isSuccess })
            store.delete(file) {}
        }
    }

    @Test
    fun `concurrent overwrites do not mix`() = runBlocking<Unit> {
        val size = 300_000
        put("0")
        repeat(10) {
            ('a'..'h').map { c -> async(Dispatchers.IO) { put(c.toString().repeat(size)) } }.awaitAll()
            val text = directory.resolve("a").readText()
            assertEquals(size, text.length)
            assertEquals(1, text.toSet().size)
        }
    }

    @Test
    fun `deleting a collection removes symlinks but not their targets`() = runBlocking<Unit> {
        directory.resolve("target").writeText("x")
        val collection = Files.createDirectory(directory.resolve("c"))
        Files.createSymbolicLink(collection.resolve("link"), directory.resolve("target"))
        assertEquals(emptyList(), store.delete(ResourcePath(listOf("c"))) {})
        assertEquals("x", directory.resolve("target").readText())
    }

    @Test
    fun `an unreadable file is forbidden`() = runBlocking<Unit> {
        put("x")
        directory.resolve("a").toFile().setReadable(false)
        val error = assertFailsWith<StoreException> { store.open(file) }
        assertEquals(StoreException.Reason.Forbidden, error.reason)
    }

    private fun property(name: String, text: String) = dav(name).let { mapOf(it to davElement(it, text)) }

    @Test
    fun `concurrent property updates are all kept`() = runBlocking<Unit> {
        put("x")
        val names = (1..100).map { "p$it" }
        names.map { name ->
            async(Dispatchers.IO) { store.updateProperties(file) { it.properties + property(name, name) } }
        }.awaitAll()
        assertEquals(names.map { dav(it) }.toSet(), store.find(file)!!.properties.keys)
    }

    @Test
    fun `properties can be as big as ZFS can replace atomically`() = runBlocking<Unit> {
        put("x")
        store.updateProperties(file) { property("p", "") }
        val room = 32 * 1024 - (Files.getAttribute(directory.resolve("a"), "user:kdav.properties") as ByteArray).size
        store.updateProperties(file) { property("p", "x".repeat(room)) }
        val error = assertFailsWith<StoreException> {
            store.updateProperties(file) { property("p", "y".repeat(room + 1)) }
        }
        assertEquals(StoreException.Reason.InsufficientStorage, error.reason)
        assertEquals("x".repeat(room), store.find(file)!!.properties.values.single().textContent)
    }

    private fun language(value: String) = mapOf(CONTENT_LANGUAGE to davElement(CONTENT_LANGUAGE, value))

    private fun attribute(name: String): String? {
        val path = directory.resolve("a")
        val view = Files.getFileAttributeView(path, UserDefinedFileAttributeView::class.java)
        return if (name in view.list()) String(Files.getAttribute(path, "user:$name") as ByteArray) else null
    }

    @Test
    fun `the language is shared with other programs`() = runBlocking<Unit> {
        put("x")
        store.updateProperties(file) { language("en-AU") + property("p", "1") }
        assertEquals("en-AU", attribute("xdg.language"))
        assertFalse("en-AU" in attribute("kdav.properties")!!)

        Files.setAttribute(directory.resolve("a"), "user:xdg.language", ByteBuffer.wrap("mi\n".toByteArray()))
        assertEquals("mi", store.find(file)!!.contentLanguage)

        store.updateProperties(file) { it.properties - CONTENT_LANGUAGE }
        assertNull(attribute("xdg.language"))
        assertEquals(setOf(dav("p")), store.find(file)!!.properties.keys)
    }

    @Test
    fun `an unusable language from another program is ignored but kept`() = runBlocking<Unit> {
        put("x")
        Files.setAttribute(directory.resolve("a"), "user:xdg.language", ByteBuffer.wrap("en_AU.UTF-8".toByteArray()))
        store.updateProperties(file) { it.properties + property("p", "1") }
        assertEquals(setOf(dav("p")), store.find(file)!!.properties.keys)
        assertEquals("en_AU.UTF-8", attribute("xdg.language"))
    }

    @Test
    fun `if the language cannot be stored the other properties are put back`() = runBlocking<Unit> {
        put("x")
        for (before in listOf(emptyMap(), language("en") + property("p", "1"))) {
            store.updateProperties(file) { before }
            val attributes = listOf("xdg.language", "kdav.properties").map { attribute(it) }
            val error = assertFailsWith<StoreException> {
                store.updateProperties(file) { language("en" + ", en".repeat(20_000)) + property("p", "2") }
            }
            assertEquals(StoreException.Reason.InsufficientStorage, error.reason)
            assertEquals(attributes, listOf("xdg.language", "kdav.properties").map { attribute(it) })
        }
    }

    @Test
    fun `content is not replaced if its properties do not fit`() = runBlocking<Unit> {
        put("one")
        val tooBig = property("p", "x".repeat(40_000))
        assertFailsWith<StoreException> {
            store.put(file, null, tooBig, {}) { it.write(ByteBuffer.wrap("two".toByteArray())) }
        }
        assertEquals("one", directory.resolve("a").readText())
    }

    @Test
    fun `damaged properties are not overwritten and do not stop a listing`() = runBlocking<Unit> {
        put("x")
        val path = directory.resolve("a")
        Files.setAttribute(path, "user:kdav.properties", ByteBuffer.wrap("junk".toByteArray()))
        assertEquals(emptyMap(), store.members(ResourcePath(emptyList())).single().resource.properties)
        assertFailsWith<IllegalStateException> { store.updateProperties(file) { property("p", "1") } }
        assertEquals("junk", String(Files.getAttribute(path, "user:kdav.properties") as ByteArray))
    }
}
