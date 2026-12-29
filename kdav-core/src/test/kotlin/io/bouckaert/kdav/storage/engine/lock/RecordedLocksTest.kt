package io.bouckaert.kdav.storage.engine.lock

import io.bouckaert.kdav.StoreTestScope
import io.bouckaert.kdav.changedStore
import io.bouckaert.kdav.storage.LockedException
import io.bouckaert.kdav.storage.MemberException
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.filesystem.ExtendedAttributes
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.linux.describe
import io.bouckaert.kdav.storeTest
import io.bouckaert.kdav.testFileSystem
import java.nio.ByteBuffer
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.deleteExisting
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Which locks cover a file that has several paths, or that another program has changed. */
class RecordedLocksTest {
    @Test
    fun `a lock that another program copied or renamed does not count`() = storeTest {
        val token = lock().token
        val locks = Files.getAttribute(directory.resolve("a"), "user:kdav.locks") as ByteArray
        directory.resolve("copy").writeText("x")
        Files.setAttribute(directory.resolve("copy"), "user:kdav.locks", ByteBuffer.wrap(locks))
        assertEquals(emptyList(), tokens(path("copy")))
        assertEquals(listOf(token), tokens())
        Files.move(directory.resolve("a"), directory.resolve("renamed"))
        assertEquals(emptyList(), tokens(path("renamed")))
    }

    @Test
    fun `a lock covers every hard link to a file`() = storeTest {
        put("x")
        Files.createLink(directory.resolve("b"), directory.resolve("a"))
        val token = lock().token
        assertEquals(listOf(token), tokens(path("b")))
        assertFailsWith<LockedException> { store.updateProperties(path("b")) { emptyMap() } }
        assertTrue(store.unlock(path("b"), token))
        assertEquals(emptyList(), tokens())
    }

    private suspend fun StoreTestScope.lockCollection(name: String): String {
        if (store.find(path(name)) == null) store.createCollection(path(name))
        return lock(path(name)).token
    }

    @Test
    fun `a lock on a collection covers hard links that another program made`() = storeTest {
        put("x")
        store.createCollection(path("c"))
        Files.createLink(directory.resolve("c/b"), directory.resolve("a"))
        val token = lockCollection("c")
        assertEquals(listOf(token), tokens())
        // The path that was recorded no longer leads to the file.
        Files.delete(directory.resolve("c/b"))
        directory.resolve("c/b").writeText("other")
        Files.createLink(directory.resolve("d"), directory.resolve("a"))
        assertEquals(emptyList(), tokens())
        assertEquals(listOf(token), tokens(path("c/b")))
    }

    @Test
    fun `old paths of a file make way for new ones`() = storeTest {
        put("x")
        lockCollection("c").also { store.unlock(path("c"), it) }
        // Each takes more than 200 bytes to record, and there is room for 8K.
        for (i in 1..60) {
            val name = "c/$i-" + "x".repeat(200)
            store.bind(file, path(name)) { _, _ -> }
            val token = lockCollection("c")
            assertEquals(listOf(token), tokens(), name)
            store.unlock(path("c"), token)
            store.unbind(path(name))
        }
        for (i in 1..60) store.bind(file, path("c/$i-" + "x".repeat(200))) { _, _ -> }
        val error = assertFailsWith<MemberException> { lockCollection("c") }
        assertEquals(StoreException.Reason.InsufficientStorage, error.reason)
        assertEquals(emptyList(), tokens())
    }

    @Test
    fun `damaged records of a file's paths are ignored`() = storeTest {
        put("x")
        store.createCollection(path("c"))
        store.bind(file, path("c/b")) { _, _ -> }
        for (content in listOf("%zz", "../a", "", "\u0000")) {
            Files.setAttribute(directory.resolve("a"), "user:kdav.bindings", ByteBuffer.wrap(content.toByteArray()))
            assertEquals(emptyList(), tokens())
            val token = lockCollection("c")
            assertEquals(listOf(token), tokens())
            store.unlock(path("c"), token)
        }
    }

    @Test
    fun `everything in a collection that joins a locked one is locked at every path`() = storeTest {
        for (name in listOf("locked", "c")) directory.resolve(name).createDirectory()
        for (name in listOf("c/a", "c/b")) directory.resolve(name).writeText("x")
        Files.createLink(directory.resolve("other"), directory.resolve("c/a"))
        val token = lock(path("locked")).token
        store.move(path("c"), path("locked/c"), setOf(token)) { _, _ -> }
        for (name in listOf("locked/c/a", "locked/c/b", "other")) assertEquals(listOf(token), tokens(path(name)), name)
    }

    @Test
    fun `a lock stays at its path when something of another kind is copied or moved there`() = storeTest {
        for (name in listOf("c", "d")) directory.resolve(name).createDirectory().resolve("b").writeText("x")
        put("x")
        Files.createLink(directory.resolve("other"), directory.resolve("d/b"))
        val token = lock().token
        assertEquals(emptyList(), store.copy(path("c"), file, true, setOf(token)) { _, _ -> }.failures)
        assertEquals(listOf(token), tokens())
        assertEquals(emptyList(), store.move(path("d"), file, setOf(token)) { _, _ -> }.failures)
        assertEquals(listOf(token), tokens())
        assertEquals(emptyList(), tokens(path("c")))
    }

    @Test
    fun `a lock does not come back with a path that another program deleted`() = storeTest {
        put("x")
        val other = Files.createLink(directory.resolve("b"), directory.resolve("a"))
        val token = lock(path("b")).token
        assertEquals(listOf(token), tokens())
        other.deleteExisting()
        store.bind(file, path("b")) { _, _ -> }
        for (path in listOf(file, path("b"))) assertEquals(emptyList(), tokens(path))
    }

    @Test
    fun `a path that could not be removed is still locked`() = storeTest {
        put("x")
        Files.createLink(directory.resolve("b"), directory.resolve("a"))
        val token = lock().token
        val real = testFileSystem()
        val broken = changedStore(directory, object : FileSystem by real {
            override fun delete(path: Path) = throw AccessDeniedException("$path")
        })
        assertFailsWith<StoreException> { broken.unbind(file, setOf(token)) }
        assertEquals(listOf(token), tokens())
        assertEquals(listOf(token), tokens(path("b")))
    }

    /** Why the path could not be removed is what the client can do something about. */
    @Test
    fun `the first failure counts if the lock cannot be put back either`() = storeTest {
        put("x")
        Files.createLink(directory.resolve("b"), directory.resolve("a"))
        val token = lock().token
        val real = testFileSystem()
        var isFull = false
        val broken = changedStore(directory, object : FileSystem by real {
            override fun delete(path: Path) {
                isFull = true
                throw AccessDeniedException("$path")
            }

            override val attributes = object : ExtendedAttributes by real.attributes {
                override fun replace(path: Path, name: String, value: ByteArray?) {
                    if (isFull) throw FileSystemException("a", null, describe(DISK_FULL))
                    real.attributes.replace(path, name, value)
                }
            }
        })
        val failure = assertFailsWith<StoreException> { broken.unbind(file, setOf(token)) }
        assertEquals(StoreException.Reason.NotPermitted, failure.reason)
        assertEquals(1, failure.cause!!.suppressed.size)
    }

    private companion object {
        /** The number that Linux has for this error. */
        const val DISK_FULL = 28
    }
}
