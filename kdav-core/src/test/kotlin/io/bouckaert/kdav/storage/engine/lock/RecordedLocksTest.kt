package io.bouckaert.kdav.storage.engine.lock

import io.bouckaert.kdav.StoreTestScope
import io.bouckaert.kdav.storage.LockedException
import io.bouckaert.kdav.storage.MemberException
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storeTest
import java.nio.ByteBuffer
import java.nio.file.Files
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
}
