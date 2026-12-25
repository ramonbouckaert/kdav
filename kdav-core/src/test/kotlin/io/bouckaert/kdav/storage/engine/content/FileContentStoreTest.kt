package io.bouckaert.kdav.storage.engine.content

import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.Upload
import io.bouckaert.kdav.storeTest
import io.bouckaert.kdav.textProperty
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import java.nio.ByteBuffer
import java.nio.file.Files
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class FileContentStoreTest {
    @Test
    fun `replacing content keeps hard links and foreign attributes`() = storeTest {
        put("one")
        val path = directory.resolve("a")
        Files.createLink(directory.resolve("b"), path)
        Files.setAttribute(path, "user:other", ByteBuffer.wrap("kept".toByteArray()))
        put("two")
        assertEquals("two", directory.resolve("b").readText())
        assertEquals("kept", String(Files.getAttribute(path, "user:other") as ByteArray))
    }

    @Test
    fun `a failed upload changes nothing and leaves nothing behind`() = storeTest {
        put("one")
        assertFailsWith<IllegalStateException> {
            store.put(file, Upload {
                it.write(ByteBuffer.wrap("tw".toByteArray()))
                error("connection lost")
            }) {}
        }
        assertEquals("one", directory.resolve("a").readText())
        assertEquals(listOf("a"), directory.listDirectoryEntries().map { it.name })
    }

    @Test
    fun `every overwrite gets a new entity tag`() = storeTest {
        val tags = (1..200).map { put("%03d".format(it)).resource.etag }
        assertEquals(tags.size, tags.toSet().size)
    }

    @Test
    fun `only one of several concurrent creations succeeds`() = storeTest {
        repeat(20) {
            val results = (1..8).map { n ->
                async(Dispatchers.IO) { runCatching { put("$n") { existing -> check(existing == null) } } }
            }.awaitAll()
            assertEquals(1, results.count { it.isSuccess })
            store.delete(file) {}
        }
    }

    @Test
    fun `concurrent overwrites do not mix`() = storeTest {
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
    fun `an unreadable file is forbidden`() = storeTest {
        put("x")
        directory.resolve("a").toFile().setReadable(false)
        val error = assertFailsWith<StoreException> { store.open(file) }
        assertEquals(StoreException.Reason.NotPermitted, error.reason)
    }

    @Test
    fun `content is not replaced if its properties do not fit`() = storeTest {
        put("one")
        val tooBig = textProperty("p", "x".repeat(40_000))
        assertFailsWith<StoreException> {
            store.put(file, Upload(properties = tooBig) { it.write(ByteBuffer.wrap("two".toByteArray())) }) {}
        }
        assertEquals("one", directory.resolve("a").readText())
    }
}
