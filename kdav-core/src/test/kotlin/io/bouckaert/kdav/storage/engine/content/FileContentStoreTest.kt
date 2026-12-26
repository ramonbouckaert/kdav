package io.bouckaert.kdav.storage.engine.content

import io.bouckaert.kdav.StoreTestScope
import io.bouckaert.kdav.changedStore
import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.Quota
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.Upload
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storeTest
import io.bouckaert.kdav.testFileSystem
import io.bouckaert.kdav.textProperty
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.deleteExisting
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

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

    /** Uploads to [file], and runs [during] before the upload is complete. */
    private suspend fun StoreTestScope.reason(during: () -> Unit) = assertFailsWith<StoreException> {
        store.put(file, Upload {
            it.write(ByteBuffer.wrap("new".toByteArray()))
            during()
        }) {}
    }.reason

    @Test
    fun `a collection that appears during an upload is not replaced`() = storeTest {
        assertEquals(Reason.IsCollection, reason { directory.resolve("a").createDirectory() })
        val replaced = directory.resolve("a")
        replaced.deleteExisting()
        replaced.writeText("one")
        assertEquals(Reason.IsCollection, reason { replaced.deleteExisting(); replaced.createDirectory() })
        assertEquals(listOf("a"), directory.listDirectoryEntries().map { it.name })
    }

    @Test
    fun `a file that is deleted during an upload is created again only if the user may do that`() = storeTest {
        val file = directory.resolve("a").apply { writeText("one") }
        directory.toFile().setWritable(false)
        val reason = reason {
            directory.toFile().setWritable(true)
            file.deleteExisting()
        }
        assertEquals(Reason.NotPermitted, reason)
        assertEquals(emptyList(), directory.listDirectoryEntries())
    }

    @Test
    fun `a file that is replaced or deleted just before it is overwritten`() = storeTest {
        val target = directory.toRealPath().resolve("a")
        val real = testFileSystem()
        val changes = listOf<() -> Unit>(
            { target.deleteExisting() },
            { Files.delete(target); target.writeText("another") },
        )
        for (change in changes) for (isBefore in listOf(true, false)) {
            target.writeText("one")
            var isChanged = false
            val fileSystem = object : FileSystem by real {
                // This is the last thing that is done before other changes are held off.
                override fun quota(path: Path): Quota {
                    if (isChanged) return real.quota(path)
                    isChanged = true
                    if (isBefore) change()
                    return real.quota(path).also { if (!isBefore) change() }
                }
            }
            changedStore(directory, fileSystem).put(file, Upload { it.write(ByteBuffer.wrap("new".toByteArray())) }) {}
            assertTrue(isChanged)
            assertEquals("new", target.readText())
            assertEquals(listOf("a"), directory.listDirectoryEntries().map { it.name })
        }
    }

    @Test
    fun `a new member gets the first name that is possible`() = storeTest {
        put("x")
        suspend fun add(collection: ResourcePath) =
            store.addMember(collection, sequenceOf(".kdav-upload-1", ".zfs", "a", "b"), Upload {}) {}
        assertEquals("b", add(ResourcePath(emptyList())).name)
        assertEquals(Reason.ParentNotFound, assertFailsWith<StoreException> { add(file) }.reason)
    }

    @Test
    fun `a new member gets another name if its first is taken at the last moment`() = storeTest {
        val collection = path("c")
        store.createCollection(collection, orderingType = "DAV:custom")
        val directory = directory.resolve("c")
        val upload = Upload { it.write(ByteBuffer.wrap("new".toByteArray())) }
        val member = store.addMember(collection, sequenceOf("a", "b"), upload, position = Position.First) {
            val other = directory.resolve("a")
            if (!Files.exists(other)) other.writeText("other")
        }
        assertEquals("b", member.name)
        assertEquals("other" to "new", directory.resolve("a").readText() to directory.resolve("b").readText())
        assertEquals(listOf("b", "a"), store.members(collection).map { it.name })
    }
}
