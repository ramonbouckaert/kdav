package io.bouckaert.kdav.protocol.method.lock

import io.bouckaert.kdav.neededPrivileges
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.webDavTest
import io.ktor.http.HttpStatusCode
import java.time.Duration
import kotlin.io.path.listDirectoryEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** kdav's own choices in LOCK. RFC conformance is tested in `standards`. */
class LockMethodTest {
    @Test
    fun `locks last an hour by default and at most a week`() = webDavTest {
        send("PUT", "/a", "x")
        val week = 7 * 24 * 3600L
        val expected = mapOf(null to 3600L, "Infinite" to week, "Second-4100000000" to week, "Second-0" to 1L)
        for ((timeout, seconds) in expected) {
            val headers = listOfNotNull(timeout).map { "Timeout" to it }.toTypedArray()
            val lock = activeLocks(lock("/a", *headers)).single()
            assertTrue(lock.seconds in (seconds - 5)..seconds, "$timeout gave ${lock.seconds}")
            unlock("/a", lock.token)
        }
    }

    @Test
    fun `a new URL that ends in a slash cannot be locked`() = webDavTest {
        assertEquals(HttpStatusCode.Conflict, lock("/new/").status)
        assertEquals(emptyList(), directory.listDirectoryEntries())
    }

    @Test
    fun `a file cannot be locked as a collection`() = webDavTest {
        send("PUT", "/a", "x")
        assertEquals(HttpStatusCode.Conflict, lock("/a/").status)
        assertEquals(emptyList(), activeLocks("/a"))
    }

    @Test
    fun `a lock can only be refreshed while it is there`() {
        var isExpired = false
        val wrap = { store: ResourceStore ->
            object : ResourceStore by store {
                override suspend fun refreshLock(path: ResourcePath, token: String, timeout: Duration): Boolean =
                    !isExpired && store.refreshLock(path, token, timeout)
            }
        }
        webDavTest(wrap = wrap) {
            val condition = "If" to "(<${lockToken("/a")}>)"
            assertEquals(200, lock("/a", condition, body = null).status.value)
            assertEquals(412, lock("/missing", condition, body = null).status.value)
            isExpired = true // just now, because it was still there when the request arrived
            val response = lock("/a", condition, body = null)
            assertEquals(412, response.status.value)
            assertEquals("lock-token-matches-request-uri", error(response).first)
        }
    }

    @Test
    fun `UNLOCK needs a token`() = webDavTest {
        val token = lockToken("/a")
        assertEquals(400, status("UNLOCK", "/a"))
        for (header in listOf("", token, "<>", "<$token", "<a b>")) {
            assertEquals(400, status("UNLOCK", "/a", "Lock-Token" to header), header)
        }
        assertEquals(1, activeLocks("/a").size)
    }

    @Test
    fun `a failure to unlock is reported with the URL of the resource`() {
        var reason = Reason.Forbidden
        val wrap = { store: ResourceStore ->
            object : ResourceStore by store {
                override suspend fun unlock(path: ResourcePath, token: String): Boolean = throw StoreException(reason)
            }
        }
        webDavTest(wrap = wrap) {
            send("PUT", "/a", "x")
            send("MKCOL", "/c")
            // This is how the store says that the lock belongs to another user.
            for ((path, href) in listOf("/a" to "/a", "/c" to "/c/", "/gone" to "/gone")) {
                assertEquals(listOf(href to "unlock"), neededPrivileges(unlock(path, "urn:x:y")))
            }
            reason = Reason.DiskFull
            assertEquals(507, unlock("/a", "urn:x:y").status.value)
        }
    }
}
