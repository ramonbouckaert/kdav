package io.bouckaert.kdav.storage.engine.resource

import io.bouckaert.kdav.changedStore
import io.bouckaert.kdav.dav
import io.bouckaert.kdav.protocol.resource.contentLanguage
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.ExtendedAttributes
import io.bouckaert.kdav.storage.filesystem.FilePermissions
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.linux.describe
import io.bouckaert.kdav.storage.metadata.Schema
import io.bouckaert.kdav.storeTest
import io.bouckaert.kdav.testFileSystem
import io.bouckaert.kdav.textProperty
import io.bouckaert.kdav.xml.CONTENT_LANGUAGE
import io.bouckaert.kdav.xml.davElement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class FilePropertyStoreTest {
    @Test
    fun `properties do not disappear while they are being changed`() = storeTest {
        put("x")
        store.updateProperties(file) { textProperty("p", "") }
        val writer = launch(Dispatchers.IO) {
            var size = 1
            while (isActive) {
                size = size * 7 % 5_003 // both longer and shorter than the one before
                store.updateProperties(file) { textProperty("p", "x".repeat(size)) }
            }
        }
        val missing = (1..4).map {
            async(Dispatchers.IO) { (1..3_000).count { store.find(file)!!.properties.isEmpty() } }
        }.awaitAll().sum()
        writer.cancelAndJoin()
        assertEquals(0, missing)
    }

    @Test
    fun `concurrent property updates are all kept`() = storeTest {
        put("x")
        val names = (1..100).map { "p$it" }
        names.map { name ->
            async(Dispatchers.IO) { store.updateProperties(file) { it.properties + textProperty(name, name) } }
        }.awaitAll()
        assertEquals(names.map { dav(it) }.toSet(), store.find(file)!!.properties.keys)
    }

    @Test
    fun `properties can be as big as ZFS can replace atomically`() = storeTest {
        put("x")
        store.updateProperties(file) { textProperty("p", "") }
        val room = 32 * 1024 - (Files.getAttribute(directory.resolve("a"), "user:kdav.properties") as ByteArray).size
        store.updateProperties(file) { textProperty("p", "x".repeat(room)) }
        val error = assertFailsWith<StoreException> {
            store.updateProperties(file) { textProperty("p", "y".repeat(room + 1)) }
        }
        assertEquals(StoreException.Reason.InsufficientStorage, error.reason)
        assertEquals("x".repeat(room), store.find(file)!!.properties.values.single().textContent)
    }

    @Test
    fun `the resource is returned as it is after the change`() = storeTest {
        put("x")
        val before = store.find(file)!!
        val changed = store.updateProperties(file, modified = Instant.EPOCH) { textProperty("p", "1") }
        val after = store.find(file)!!
        assertNotEquals(before.etag, changed.etag)
        assertEquals(after.etag to after.modified, changed.etag to changed.modified)
        assertEquals(setOf(dav("p")), changed.properties.keys)
    }

    @Test
    fun `nothing changes if the permission to execute cannot`() = storeTest {
        put("x")
        store.updateProperties(file) { textProperty("p", "1") }
        val real = testFileSystem()
        val changed = changedStore(directory, object : FileSystem by real {
            override val permissions = object : FilePermissions by real.permissions {
                override fun setExecutable(file: Entry, isExecutable: Boolean) = throw AccessDeniedException("a")
            }
        })
        val before = store.find(file)!!
        val error = assertFailsWith<StoreException> {
            changed.updateProperties(file, modified = Instant.EPOCH, isExecutable = true) { textProperty("p", "2") }
        }
        assertEquals(StoreException.Reason.NotPermitted, error.reason)
        val after = store.find(file)!!
        assertEquals(before.modified to before.etag, after.modified to after.etag)
        assertEquals("1", after.properties.values.single().textContent)
    }

    /** On a full disk, attributes can neither be written nor put back, but the rest can. */
    @Test
    fun `whatever can be undone is undone`() = storeTest {
        put("x")
        val real = testFileSystem()
        var isFull = false
        val changed = changedStore(directory, object : FileSystem by real {
            override val attributes = object : ExtendedAttributes by real.attributes {
                override fun replace(path: Path, name: String, value: ByteArray?) {
                    if (name == Schema.properties.name) isFull = true
                    if (isFull) throw FileSystemException("a", null, describe(DISK_FULL))
                    real.attributes.replace(path, name, value)
                }
            }
        })
        val before = store.find(file)!!
        val error = assertFailsWith<StoreException> {
            changed.updateProperties(file, modified = Instant.EPOCH, isExecutable = true) { textProperty("p", "1") }
        }
        assertEquals(StoreException.Reason.DiskFull, error.reason)
        assertEquals(1, error.cause!!.suppressed.size)
        val after = store.find(file)!!
        assertEquals(before.modified to before.isExecutable, after.modified to after.isExecutable)
        assertEquals(emptyMap(), after.properties)
    }

    private fun language(value: String) = mapOf(CONTENT_LANGUAGE to davElement(CONTENT_LANGUAGE, value))

    @Test
    fun `the language is shared with other programs`() = storeTest {
        put("x")
        store.updateProperties(file) { language("en-AU") + textProperty("p", "1") }
        assertEquals("en-AU", attribute("xdg.language"))
        assertFalse("en-AU" in attribute("kdav.properties")!!)

        Files.setAttribute(directory.resolve("a"), "user:xdg.language", ByteBuffer.wrap("mi\n".toByteArray()))
        assertEquals("mi", store.find(file)!!.contentLanguage)

        store.updateProperties(file) { it.properties - CONTENT_LANGUAGE }
        assertNull(attribute("xdg.language"))
        assertEquals(setOf(dav("p")), store.find(file)!!.properties.keys)
    }

    @Test
    fun `an unusable language from another program is ignored but kept`() = storeTest {
        put("x")
        Files.setAttribute(directory.resolve("a"), "user:xdg.language", ByteBuffer.wrap("en_AU.UTF-8".toByteArray()))
        store.updateProperties(file) { it.properties + textProperty("p", "1") }
        assertEquals(setOf(dav("p")), store.find(file)!!.properties.keys)
        assertEquals("en_AU.UTF-8", attribute("xdg.language"))
    }

    @Test
    fun `if the language cannot be stored the other properties are put back`() = storeTest {
        put("x")
        for (before in listOf(emptyMap(), language("en") + textProperty("p", "1"))) {
            store.updateProperties(file) { before }
            val attributes = listOf("xdg.language", "kdav.properties").map { attribute(it) }
            val error = assertFailsWith<StoreException> {
                store.updateProperties(file) { language("en" + ", en".repeat(20_000)) + textProperty("p", "2") }
            }
            assertEquals(StoreException.Reason.InsufficientStorage, error.reason)
            assertEquals(attributes, listOf("xdg.language", "kdav.properties").map { attribute(it) })
        }
    }

    @Test
    fun `damaged properties are not overwritten and do not stop a listing`() = storeTest {
        put("x")
        val path = directory.resolve("a")
        Files.setAttribute(path, "user:kdav.properties", ByteBuffer.wrap("junk".toByteArray()))
        assertEquals(emptyMap(), store.members(ResourcePath(emptyList())).single().resource.properties)
        assertFailsWith<IllegalStateException> { store.updateProperties(file) { textProperty("p", "1") } }
        assertEquals("junk", String(Files.getAttribute(path, "user:kdav.properties") as ByteArray))
    }

    private companion object {
        /** The number that Linux has for this error. */
        const val DISK_FULL = 28
    }
}
