package io.bouckaert.kdav.storage.engine.lock

import io.bouckaert.kdav.dav
import io.bouckaert.kdav.lockRequest
import io.bouckaert.kdav.storage.LockedException
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.Upload
import io.bouckaert.kdav.storeTest
import io.bouckaert.kdav.testStore
import io.bouckaert.kdav.xml.davElement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import org.w3c.dom.Element
import java.nio.ByteBuffer
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import kotlin.io.path.deleteExisting
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** How locks are granted and recorded. */
class FileLockStoreTest {
    @Test
    fun `locks survive a restart`() = storeTest {
        val names = listOf("a", "50% of ü?#&", "tab\tand\u0001control")
        for (name in names) {
            val path = path(name)
            val lock = lock(path)
            val found = testStore(directory).find(path)!!.locks.single()
            assertEquals(lock.token, found.token)
            assertEquals(path.segments, found.root.segments)
            assertEquals(lock.expires, found.expires)
        }
    }

    @Test
    fun `a lock expires unless it is refreshed`() = storeTest {
        var now = Instant.parse("2026-01-01T00:00:00Z")
        val store = testStore(directory, clock = { now })
        val token = lock(store = store).token
        now += Duration.ofSeconds(59)
        assertEquals(Duration.ofSeconds(1), store.find(file)!!.locks.single().remaining)
        assertTrue(store.refreshLock(file, token, Duration.ofMinutes(2)))
        now += Duration.ofSeconds(119)
        assertFailsWith<LockedException> { store.delete(file) {} }
        now += Duration.ofSeconds(1)
        assertEquals(emptyList(), store.find(file)!!.locks)
        assertFalse(store.refreshLock(file, token, Duration.ofMinutes(2)))
        assertFalse(store.unlock(file, token))
        assertEquals(emptyList(), store.delete(file) {})
    }

    @Test
    fun `only one of several concurrent locks is granted`() = storeTest {
        repeat(20) { round ->
            val path = path("new$round")
            val results = List(8) { async(Dispatchers.IO) { runCatching { lock(path) } } }.awaitAll()
            assertEquals(listOf(results.single { it.isSuccess }.getOrThrow().token), tokens(path))
            assertTrue(results.mapNotNull { it.exceptionOrNull() }.all { it is LockedException && it.isConflict })
        }
        assertEquals(20, directory.listDirectoryEntries().size)
    }

    @Test
    fun `a lock granted during an upload stops it`() = storeTest {
        for (name in listOf("a", "new")) {
            if (name == "a") put("one")
            assertFailsWith<LockedException> {
                store.put(path(name), Upload {
                    it.write(ByteBuffer.wrap("two".toByteArray()))
                    lock(path(name))
                }) {}
            }
            assertEquals(if (name == "a") "one" else "", directory.resolve(name).readText())
        }
    }

    @Test
    fun `damaged locks are ignored and can be replaced`() = storeTest {
        put("x")
        for (content in listOf("junk", "<D:lockdiscovery xmlns:D='DAV:'><D:activelock/></D:lockdiscovery>")) {
            Files.setAttribute(directory.resolve("a"), "user:kdav.locks", ByteBuffer.wrap(content.toByteArray()))
            assertEquals(emptyList(), tokens())
            val token = lock().token
            assertEquals(listOf(token), tokens())
            store.unlock(file, token)
        }
    }

    @Test
    fun `an owner that cannot be stored is refused and other locks stay`() = storeTest {
        put("x")
        val token = lock(request = lockRequest(isExclusive = false)).token
        // XML nested deeper than kdav will read.
        val nested = davElement(dav("owner"), "")
        var innermost = nested
        repeat(198) {
            innermost = innermost.appendChild(nested.ownerDocument.createElementNS("DAV:", "D:x")) as Element
        }
        for (owner in listOf(davElement(dav("owner"), "x".repeat(20_000)), nested)) {
            val error = assertFailsWith<StoreException> { lock(request = lockRequest(isExclusive = false, owner)) }
            assertEquals(StoreException.Reason.InsufficientStorage, error.reason)
            assertEquals(listOf(token), tokens())
        }
    }

    @Test
    fun `locking changes neither the entity tag nor the modification time`() = storeTest {
        val before = put("x").resource
        val token = lock().token
        store.unlock(file, token)
        val after = store.find(file)!!
        assertEquals(before.etag, after.etag)
        assertEquals(before.modified, after.modified)
        assertNull(attribute("kdav.locks"))
    }

    @Test
    fun `a new lock does not replace what has just appeared`() = storeTest {
        val target = directory.resolve("a")
        val changes = listOf<Pair<Reason, () -> Unit>>(
            Reason.AlreadyExists to { target.writeText("x") },
            Reason.NameNotAllowed to { Files.createSymbolicLink(target, directory) },
        )
        for ((reason, change) in changes) {
            // The check runs after the store has found nothing there.
            val failure = assertFailsWith<StoreException> { store.lock(file, lockRequest()) { change() } }
            assertEquals(reason, failure.reason)
            target.deleteExisting()
        }
    }
}
